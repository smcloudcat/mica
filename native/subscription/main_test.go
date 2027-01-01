package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"io"
	"strings"
	"testing"

	"filippo.io/age"
	"filippo.io/age/armor"
)

const sample = "proxies: [{name: Test, type: socks5, server: node.example, port: 443}]"

func TestBase64(t *testing.T) {
	plain := []byte(sample + "\n# 传输格式\n")
	for _, enc := range []*base64.Encoding{base64.StdEncoding, base64.RawURLEncoding} {
		s := enc.EncodeToString(plain)
		for _, mode := range []string{"auto", "base64"} {
			got, err := decode([]byte("\ufeff "+s[:25]+"\r\n"+s[25:]), mode, "")
			if err != nil || !bytes.Equal(got, plain) {
				t.Fatal("base64 decode", mode, err)
			}
		}
	}
	got, err := decode(plain, "auto", "")
	if err != nil || !bytes.Equal(got, plain) {
		t.Fatal("plain YAML changed")
	}
}

func TestAESInterop(t *testing.T) {
	// Node crypto AES-128-CBC test vector, prefix IV, PKCS#7 padding.
	const input = "AwMDAwMDAwMDAwMDAwMDA6YtixY6g/lTwNurPnpvdkyemBXr08fhaMSmErEkpw5E2xC7dd2WtcXBHIiv+hmhcCxnWDlaxPUlRo8rl8RXaFB6MytgKQRtAOWA6kLLKQUV"
	for _, mode := range []string{"auto", "aes"} {
		got, err := decode([]byte(input), mode, "local fixture only")
		if err != nil || string(got) != sample {
			t.Fatal("AES import failed", err)
		}
		for _, secret := range []string{"", "incorrect"} {
			if got, err := decode([]byte(input), mode, secret); err == nil || got != nil {
				t.Fatal("invalid password accepted")
			}
		}
	}
}

func seal(t *testing.T, recipient age.Recipient, data []byte, armored bool) []byte {
	t.Helper()
	var b bytes.Buffer
	var output io.Writer = &b
	var wrap io.WriteCloser
	if armored {
		wrap = armor.NewWriter(&b)
		output = wrap
	}
	w, err := age.Encrypt(output, recipient)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := w.Write(data); err != nil {
		t.Fatal(err)
	}
	if err := w.Close(); err != nil {
		t.Fatal(err)
	}
	if wrap != nil {
		if err := wrap.Close(); err != nil {
			t.Fatal(err)
		}
	}
	return b.Bytes()
}

func TestAgeInterop(t *testing.T) {
	const secret = " synthetic passphrase with spaces "
	r, err := age.NewScryptRecipient(secret)
	if err != nil {
		t.Fatal(err)
	}
	r.SetWorkFactor(10)
	id, err := age.GenerateX25519Identity()
	if err != nil {
		t.Fatal(err)
	}
	for _, test := range []struct {
		recipient age.Recipient
		password  string
		armored   bool
	}{
		{r, secret, false}, {r, secret, true}, {id.Recipient(), id.String(), false}, {id.Recipient(), id.String(), true},
	} {
		sealed := seal(t, test.recipient, []byte(sample), test.armored)
		for _, mode := range []string{"age", "auto"} {
			for _, data := range [][]byte{sealed, []byte(base64.StdEncoding.EncodeToString(sealed))} {
				got, err := decode(data, mode, test.password)
				if err != nil || string(got) != sample {
					t.Fatal("age import failed", mode, err)
				}
			}
		}
		if got, err := decode(sealed, "age", "wrong"); err != badSecret || got != nil {
			t.Fatal("wrong age passphrase was accepted")
		}
	}
	long := seal(t, r, bytes.Repeat([]byte(sample), 1600), false)
	long[len(long)-1] ^= 1
	if got, err := decode(long, "age", secret); err != badSecret || got != nil {
		t.Fatal("unauthenticated final chunk released data")
	}
	blocked := bytes.Replace(long, []byte(" 10\n"), []byte(" 25\n"), 1)
	if got, err := decode(blocked, "auto", secret); err != badSecret || got != nil {
		t.Fatal("oversize scrypt request accepted")
	}
}

func TestLinkImport(t *testing.T) {
	ss := base64.RawURLEncoding.EncodeToString([]byte("aes-128-gcm:example"))
	vmess := base64.StdEncoding.EncodeToString([]byte(`{"ps":"V","add":"vm.example","id":"test","port":"443","tls":"tls","net":"ws","path":"/a"}`))
	links := []string{
		"ss://" + ss + "@ss.example:443#SS", "vmess://" + vmess,
		"vless://fixture@vless.example:443?type=grpc&serviceName=demo&security=reality&pbk=sample&sid=ff&sni=web.example#Node%20A",
		"trojan://pass%40word@trojan.example:443?allowInsecure=1#unsafe",
		"socks5://socks.example:443", "https://test:fixture@http.example:443", "hy2://pass@h.example:443", "tuic://id:pass@t.example:443",
	}
	encoded := base64.RawURLEncoding.EncodeToString([]byte(strings.Join(links, "\r\n")))
	got, err := decode([]byte(encoded), "auto", "")
	var c struct {
		Proxies []node `json:"proxies"`
	}
	if err != nil || json.Unmarshal(got, &c) != nil || len(c.Proxies) != len(links) {
		t.Fatal("link conversion", err)
	}
	p := c.Proxies
	if p[0]["cipher"] != "aes-128-gcm" || p[1]["network"] != "ws" || p[2]["name"] != "Node A" || p[2]["tls"] != true || p[2]["servername"] != "web.example" || p[3]["skip-cert-verify"] != true || p[3]["password"] != "pass@word" || p[4]["name"] != "socks5-5" || p[5]["tls"] != true || p[6]["type"] != "hysteria2" {
		t.Fatal("converted link fields changed")
	}
}

func TestReject(t *testing.T) {
	for _, c := range []struct{ body, mode, secret string }{
		{"@@@", "base64", ""}, {sample, "aes", "x"}, {sample, "auto", "x"}, {sample, "age", "x"},
		{sample, "unknown", ""}, {"AA==", "aes", "test"}, {"", "auto", ""}, {strings.Repeat("a", limit+1), "auto", ""},
		{"socks5://host:443\ninvalid", "auto", ""}, {"file:///x", "auto", ""}, {"vless://id@host:443?type=unknown", "auto", ""},
		{strings.Repeat("socks5://node.example:443\n", 3001), "auto", ""},
	} {
		if b, err := decode([]byte(c.body), c.mode, c.secret); err == nil || b != nil {
			t.Fatal("invalid input was accepted", c.mode)
		}
	}
}
