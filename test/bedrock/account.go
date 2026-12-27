package main

import (
	"context"
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/url"
	"os"
	"time"

	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol/login"
)

// serveAccounts stands in for Microsoft's authorization service. Its key is made on the spot, and /token signs
// anything: bad says what should be wrong with it.
func serveAccounts(address string) int {
	key, _ := rsa.GenerateKey(rand.Reader, 2048)
	stranger, _ := rsa.GenerateKey(rand.Reader, 2048)
	issuer := "http://" + address
	encode := base64.RawURLEncoding.EncodeToString
	reply := func(value any) http.HandlerFunc {
		return func(w http.ResponseWriter, _ *http.Request) { _ = json.NewEncoder(w).Encode(value) }
	}
	http.HandleFunc("/.well-known/openid-configuration", reply(fields{"issuer": issuer, "jwks_uri": issuer + "/keys"}))
	http.HandleFunc("/keys", reply(fields{"keys": []fields{{
		"kty": "RSA", "use": "sig", "alg": "RS256", "kid": "test", "n": encode(key.N.Bytes()), "e": encode(big.NewInt(int64(key.E)).Bytes()),
	}}}))
	http.HandleFunc("/token", func(w http.ResponseWriter, r *http.Request) {
		q, signer, end := r.URL.Query(), key, time.Now().Add(time.Hour)
		claims := fields{"iss": issuer, "aud": "api://auth-minecraft-services/multiplayer", "cpk": q.Get("cpk"), "xid": q.Get("xid"), "xname": q.Get("name")}
		switch q.Get("bad") {
		case "expired":
			end = time.Now().Add(-time.Hour)
		case "stranger":
			signer = stranger
		case "audience":
			claims["aud"] = "api://something-else"
		case "stolen":
			other, _ := ecdsa.GenerateKey(elliptic.P384(), rand.Reader)
			claims["cpk"] = login.MarshalPublicKey(&other.PublicKey)
		}
		claims["exp"], claims["nbf"] = end.Unix(), end.Add(-2*time.Hour).Unix()
		body, _ := json.Marshal(claims)
		text := encode([]byte(`{"alg":"RS256","typ":"JWT","kid":"test"}`)) + "." + encode(body)
		sum := sha256.Sum256([]byte(text))
		signature, _ := rsa.SignPKCS1v15(rand.Reader, signer, crypto.SHA256, sum[:])
		_, _ = io.WriteString(w, text+"."+encode(signature))
	})
	l, err := net.Listen("tcp", address)
	if err != nil {
		emit("error", fields{"message": err.Error()})
		return 1
	}
	emit("serving", nil)
	go func() { _ = http.Serve(l, nil) }()
	_, _ = io.Copy(io.Discard, os.Stdin)
	return 0
}

// account is NetherNet for a player with an account: it gets a token for the key of the connection.
type account struct {
	minecraft.NetherNet
	issuer, name, bad string
	token             string
}

func (a *account) DialContextIdentity(ctx context.Context, address, _ string, key *ecdsa.PrivateKey) (net.Conn, error) {
	q := url.Values{"cpk": {login.MarshalPublicKey(&key.PublicKey)}, "name": {a.name}, "xid": {"account " + a.name}, "bad": {a.bad}}
	answer, err := http.Get(a.issuer + "/token?" + q.Encode())
	if err != nil {
		return nil, err
	}
	defer answer.Body.Close()
	token, err := io.ReadAll(answer.Body)
	if err != nil {
		return nil, err
	}
	a.token = string(token)
	return a.NetherNet.DialContextIdentity(ctx, address, "", key)
}

// signIn puts the token into a login request, in place of the one the client signed itself.
func (a *account) signIn(request []byte) ([]byte, error) {
	size := binary.LittleEndian.Uint32(request)
	var head map[string]any
	if err := json.Unmarshal(request[4:4+size], &head); err != nil {
		return nil, fmt.Errorf("own login request: %w", err)
	}
	head["AuthenticationType"], head["Token"] = 0, a.token
	line, err := json.Marshal(head)
	if err != nil {
		return nil, err
	}
	return append(append(binary.LittleEndian.AppendUint32(nil, uint32(len(line))), line...), request[4+size:]...), nil
}
