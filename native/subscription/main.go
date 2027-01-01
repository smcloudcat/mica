// Mica subscription decoder. One request per process; no files or network.
package main

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/md5"
	"encoding/base64"
	"errors"
	"io"
	"os"
	"strings"
	"unicode/utf8"

	"filippo.io/age"
	"filippo.io/age/armor"
)

const limit = 2 << 20
const passwordLimit = 1024

var (
	badInput     = errors.New("订阅内容为空或格式不正确")
	tooLarge     = errors.New("订阅或解码结果不能超过 2 MiB")
	badBase64    = errors.New("Base64 订阅格式不正确")
	needPassword = errors.New("加密订阅需要解密密码或 AGE 私钥")
	badSecret    = errors.New("订阅解密失败，请检查解密方式和密码")
	badURI       = errors.New("订阅中的节点链接格式或协议不受支持")
)

func main() {
	// stdin: UTF-8 secret, LF, then unmodified subscription bytes. Only the
	// non-sensitive format identifier is passed on the command line.
	packet, err := io.ReadAll(io.LimitReader(os.Stdin, limit+passwordLimit+2))
	secret, body, ok := bytes.Cut(packet, []byte{'\n'})
	if err != nil || len(os.Args) != 2 || !ok || len(secret) > passwordLimit || !utf8.Valid(secret) || bytes.ContainsAny(secret, "\r\x00") {
		os.Exit(1)
	}
	text, err := decode(body, os.Args[1], string(secret))
	clear(secret)
	if err != nil {
		// Only fixed messages may leave this process on failure. Never forward
		// parser errors, which can include credentials or raw input.
		io.WriteString(os.Stdout, err.Error())
		os.Exit(2)
	}
	if _, err := os.Stdout.Write(text); err != nil {
		os.Exit(1)
	}
}

func unbase64(data []byte) ([]byte, error) {
	compact := strings.NewReplacer(" ", "", "\t", "", "\r", "", "\n", "").Replace(string(data))
	enc := base64.StdEncoding
	if strings.ContainsAny(compact, "-_") {
		enc = base64.URLEncoding
	}
	if !strings.Contains(compact, "=") {
		enc = enc.WithPadding(base64.NoPadding)
	}
	b, err := enc.Strict().DecodeString(compact)
	if err != nil || len(b) == 0 {
		return nil, badBase64
	}
	return b, nil
}

func isAge(data []byte) bool {
	return bytes.HasPrefix(data, []byte("age-encryption.org/v1\n")) || bytes.HasPrefix(data, []byte(armor.Header))
}

func decode(body []byte, mode, secret string) ([]byte, error) {
	if len(body) > limit {
		return nil, tooLarge
	}
	if len(body) == 0 {
		return nil, badInput
	}
	body = bytes.TrimPrefix(body, []byte{0xef, 0xbb, 0xbf})
	if mode != "auto" && mode != "base64" && mode != "aes" && mode != "age" {
		return nil, badInput
	}
	// Binary age ciphertext can end in whitespace. Never trim those bytes.
	wrapped := false
	if !isAge(body) || mode == "base64" {
		if b, err := unbase64(body); err == nil {
			body, wrapped = b, true
		} else if mode == "base64" || mode == "aes" {
			return nil, badBase64
		}
	}
	if mode == "auto" || mode == "base64" {
		switch {
		case isAge(body):
			mode = "age"
		case wrapped && (secret != "" || !utf8.Valid(body) || bytes.IndexByte(body, 0) >= 0):
			mode = "aes"
		case secret != "":
			return nil, badSecret
		}
	}
	if mode == "aes" || mode == "age" {
		if secret == "" {
			return nil, needPassword
		}
		var err error
		if mode == "age" {
			body, err = decryptAge(body, secret)
		} else {
			body, err = decryptAES(body, secret)
		}
		if err != nil || !utf8.Valid(body) {
			return nil, badSecret
		}
		// Some providers encrypt a Base64-encoded URI list, not the list itself.
		if b, err := unbase64(body); err == nil {
			body = b
		}
	}
	body = bytes.TrimPrefix(body, []byte{0xef, 0xbb, 0xbf})
	if len(bytes.TrimSpace(body)) == 0 || !utf8.Valid(body) || bytes.IndexByte(body, 0) >= 0 {
		return nil, badInput
	}
	if isURIList(body) {
		return convertLinks(body)
	}
	return body, nil
}

// Compatibility only: Karing subscription-encryption AES-128-CBC with a
// prefixed IV. This legacy format is unauthenticated; TLS and downstream
// node validation are still required. Never use it to create new backups.
func decryptAES(data []byte, secret string) ([]byte, error) {
	if len(data) < 2*aes.BlockSize || len(data)%aes.BlockSize != 0 {
		return nil, badSecret
	}
	key := md5.Sum([]byte(secret))
	block, err := aes.NewCipher(key[:])
	if err != nil {
		return nil, badSecret
	}
	plain := data[aes.BlockSize:]
	cipher.NewCBCDecrypter(block, data[:aes.BlockSize]).CryptBlocks(plain, plain)
	n := int(plain[len(plain)-1])
	if n == 0 || n > aes.BlockSize || !bytes.Equal(plain[len(plain)-n:], bytes.Repeat([]byte{byte(n)}, n)) {
		return nil, badSecret
	}
	return plain[:len(plain)-n], nil
}

func decryptAge(data []byte, secret string) ([]byte, error) {
	var input io.Reader = bytes.NewReader(data)
	if bytes.HasPrefix(data, []byte(armor.Header)) {
		input = armor.NewReader(input)
	}
	var id age.Identity
	if strings.HasPrefix(secret, "AGE-SECRET-KEY-1") {
		key, err := age.ParseX25519Identity(secret)
		if err != nil {
			return nil, badSecret
		}
		id = key
	} else {
		key, err := age.NewScryptIdentity(secret)
		if err != nil {
			return nil, badSecret
		}
		key.SetMaxWorkFactor(18)
		id = key
	}
	r, err := age.Decrypt(input, id)
	if err != nil {
		return nil, badSecret
	}
	// Verify the final chunk before releasing any plaintext to the parent.
	b, err := io.ReadAll(io.LimitReader(r, limit+1))
	if err != nil || len(b) > limit {
		return nil, badSecret
	}
	return b, nil
}
