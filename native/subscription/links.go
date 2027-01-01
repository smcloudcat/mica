package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"fmt"
	"net/url"
	"strconv"
	"strings"
	"unicode/utf8"
)

// Translate only the supported URI fields. Both callers subsequently validate
// this JSON through their existing Clash parser, just like pasted YAML.
type node map[string]any

func isURIList(body []byte) bool {
	first, _, _ := bytes.Cut(bytes.TrimSpace(body), []byte{'\n'})
	scheme, _, ok := strings.Cut(string(first), "://")
	return ok && len(scheme) <= 16 && !strings.ContainsAny(scheme, " :\t")
}

func convertLinks(body []byte) ([]byte, error) {
	var nodes []node
	s := bufio.NewScanner(bytes.NewReader(body))
	for s.Scan() {
		line := strings.TrimSpace(s.Text())
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		if len(nodes) >= 3000 {
			return nil, badURI
		}
		n, err := parseLink(line)
		if err != nil {
			return nil, badURI
		}
		if n["name"] == "" {
			n["name"] = fmt.Sprintf("%s-%d", n["type"], len(nodes)+1)
		}
		nodes = append(nodes, n)
	}
	if s.Err() != nil || len(nodes) == 0 {
		return nil, badURI
	}
	result, err := json.Marshal(map[string][]node{"proxies": nodes})
	if err != nil || len(result) > limit {
		return nil, tooLarge
	}
	return result, nil
}

func parseLink(line string) (node, error) {
	scheme, raw, ok := strings.Cut(line, "://")
	if !ok {
		return nil, badURI
	}
	if scheme == "vmess" {
		return parseVMess(raw)
	}
	if scheme == "ss" && !strings.Contains(strings.SplitN(raw, "#", 2)[0], "@") {
		encoded, label, _ := strings.Cut(raw, "#")
		b, err := unbase64([]byte(encoded))
		if err != nil || !utf8.Valid(b) {
			return nil, badURI
		}
		userInfo, host, ok := strings.Cut(string(b), "@")
		method, password, split := strings.Cut(userInfo, ":")
		if !ok || !split {
			return nil, badURI
		}
		line = "ss://" + url.UserPassword(method, password).String() + "@" + host + "#" + label
	}
	u, err := url.Parse(line)
	if err != nil || u.Hostname() == "" || (u.Path != "" && u.Path != "/") {
		return nil, badURI
	}
	port, err := strconv.Atoi(u.Port())
	if err != nil || port < 1 || port > 65535 {
		return nil, badURI
	}
	q, err := url.ParseQuery(u.RawQuery)
	if err != nil || q.Has("plugin") {
		return nil, badURI
	}
	n := node{"type": scheme, "name": u.Fragment, "server": u.Hostname(), "port": port}
	user := u.User.Username()
	pass, hasPass := u.User.Password()
	if user == "" && scheme != "socks5" && scheme != "http" && scheme != "https" {
		return nil, badURI
	}
	for _, key := range []string{"allowInsecure", "insecure", "allow_insecure", "skip-cert-verify"} {
		for _, value := range q[key] {
			if value != "0" && !strings.EqualFold(value, "false") {
				n["skip-cert-verify"] = true
			}
		}
	}
	switch scheme {
	case "ss":
		if !hasPass {
			b, err := unbase64([]byte(user))
			if err != nil || !utf8.Valid(b) {
				return nil, badURI
			}
			user, pass, _ = strings.Cut(string(b), ":")
		}
		if user == "" || pass == "" {
			return nil, badURI
		}
		n["cipher"], n["password"] = user, pass
	case "trojan", "vless":
		if hasPass {
			return nil, badURI
		}
		if scheme == "trojan" {
			n["password"] = user
		} else {
			n["uuid"] = user
			if q.Get("flow") != "" {
				n["flow"] = q.Get("flow")
			}
			switch q.Get("security") {
			case "reality":
				if q.Get("pbk") == "" {
					return nil, badURI
				}
				n["reality-opts"] = node{"public-key": q.Get("pbk"), "short-id": q.Get("sid")}
				n["tls"] = true
			case "tls":
				n["tls"] = true
			case "", "none":
			default:
				return nil, badURI
			}
		}
		if !transport(n, q.Get("type"), q.Get("host"), q.Get("path"), q.Get("serviceName")) {
			return nil, badURI
		}
	case "hysteria2", "hy2":
		n["type"], n["password"] = "hysteria2", user
		if hasPass {
			n["password"] = user + ":" + pass
		}
		if q.Get("obfs") != "" {
			n["obfs"], n["obfs-password"] = q.Get("obfs"), q.Get("obfs-password")
		}
	case "tuic":
		if !hasPass {
			return nil, badURI
		}
		n["uuid"], n["password"] = user, pass
	case "http", "https", "socks5":
		if scheme == "https" {
			n["type"], n["tls"] = "http", true
		}
		if user != "" {
			n["username"], n["password"] = user, pass
		}
	default:
		return nil, badURI
	}
	if sni := q.Get("sni"); sni != "" {
		if scheme == "vless" {
			n["servername"] = sni
		} else {
			n["sni"] = sni
		}
	}
	if q.Get("fp") != "" {
		n["client-fingerprint"] = q.Get("fp")
	}
	if q.Get("alpn") != "" {
		n["alpn"] = strings.Split(q.Get("alpn"), ",")
	}
	return n, nil
}

func transport(n node, network, host, path, service string) bool {
	switch network {
	case "", "tcp":
		return true
	case "ws":
		opts := node{"path": path}
		if host != "" {
			opts["headers"] = node{"Host": host}
		}
		n["ws-opts"] = opts
	case "grpc":
		n["grpc-opts"] = node{"grpc-service-name": service}
	default:
		return false
	}
	n["network"] = network
	return true
}

func parseVMess(encoded string) (node, error) {
	b, err := unbase64([]byte(encoded))
	var v map[string]any
	if err != nil || !utf8.Valid(b) || json.Unmarshal(b, &v) != nil {
		return nil, badURI
	}
	field := func(k string) string { s, _ := v[k].(string); return s }
	port, err := strconv.Atoi(fmt.Sprint(v["port"]))
	if err != nil || field("id") == "" || field("add") == "" || (field("tls") != "" && field("tls") != "tls" && field("tls") != "none") {
		return nil, badURI
	}
	aid, _ := strconv.Atoi(fmt.Sprint(v["aid"]))
	method := field("scy")
	if method == "" {
		method = "auto"
	}
	n := node{"type": "vmess", "name": field("ps"), "server": field("add"), "port": port, "uuid": field("id"), "alterId": aid, "cipher": method, "tls": field("tls") == "tls", "servername": field("sni")}
	for _, k := range []string{"allowInsecure", "insecure", "skip-cert-verify"} {
		if x, ok := v[k]; ok && fmt.Sprint(x) != "0" && fmt.Sprint(x) != "false" {
			n["skip-cert-verify"] = true
		}
	}
	if !transport(n, field("net"), field("host"), field("path"), field("path")) {
		return nil, badURI
	}
	return n, nil
}
