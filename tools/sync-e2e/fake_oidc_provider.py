"""A local OpenID Connect provider, to try browser sign-in and the sync without a real one
(docs/GOOGLE-SIGNIN.md, "Verificar el progreso entre dispositivos"). Never for production: it signs in
whoever the page, or `?as=`, names.

    openssl genrsa -out /tmp/op.pem 2048 && python3 tools/sync-e2e/fake_oidc_provider.py 8097 /tmp/op.pem

Discovery, authorize, token (checks PKCE and the client secret) and keys; RS256 through the openssl CLI."""
import base64, hashlib, json, subprocess, sys, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(sys.argv[1]); KEY = sys.argv[2]
ISSUER = f"http://localhost:{PORT}"
CLIENT_ID, CLIENT_SECRET = "glosso-e2e", "e2e-secret"
codes = {}

def b64(b): return base64.urlsafe_b64encode(b).rstrip(b"=").decode()

def modulus():
    out = subprocess.run(["openssl", "rsa", "-in", KEY, "-noout", "-modulus"], capture_output=True, text=True).stdout
    return bytes.fromhex(out.strip().split("=")[1])

def sign(claims):
    head = b64(json.dumps({"alg": "RS256", "kid": "e2e", "typ": "JWT"}).encode())
    body = b64(json.dumps(claims).encode())
    sig = subprocess.run(["openssl", "dgst", "-sha256", "-sign", KEY], input=f"{head}.{body}".encode(), capture_output=True).stdout
    return f"{head}.{body}.{b64(sig)}"

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def send(self, status, body, ctype="application/json", headers=()):
        data = body.encode()
        self.send_response(status); self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(data)))
        for k, v in headers: self.send_header(k, v)
        self.end_headers(); self.wfile.write(data)
    def do_GET(self):
        url = urllib.parse.urlparse(self.path); q = dict(urllib.parse.parse_qsl(url.query))
        if url.path == "/.well-known/openid-configuration":
            return self.send(200, json.dumps({"issuer": ISSUER, "authorization_endpoint": ISSUER + "/authorize", "token_endpoint": ISSUER + "/token", "jwks_uri": ISSUER + "/keys"}))
        if url.path == "/keys":
            return self.send(200, json.dumps({"keys": [{"kty": "RSA", "kid": "e2e", "alg": "RS256", "use": "sig", "n": b64(modulus()), "e": "AQAB"}]}))
        if url.path == "/authorize":
            if "as" not in q:
                form = "".join(f'<input type="hidden" name="{k}" value="{v}">' for k, v in q.items())
                return self.send(200, f'<html><body style="font:18px system-ui;margin:15vh auto;max-width:20em"><h2>Test ID</h2><p>A local stand-in for a real sign-in provider.</p><form>{form}<label>Who are you? <input name="as" value="ana"></label> <button>Sign in</button></form></body></html>', "text/html")
            code = b64(hashlib.sha256(f"{time.time()}{q}".encode()).digest())
            codes[code] = q
            return self.send(302, "", headers=[("Location", q["redirect_uri"] + "?" + urllib.parse.urlencode({"code": code, "state": q["state"]}))])
        self.send(404, "{}")
    def do_POST(self):
        form = dict(urllib.parse.parse_qsl(self.rfile.read(int(self.headers["Content-Length"])).decode()))
        q = codes.pop(form.get("code"), None)
        ok = q and form.get("client_secret") == CLIENT_SECRET and form.get("redirect_uri") == q["redirect_uri"] and \
            b64(hashlib.sha256(form.get("code_verifier", "").encode()).digest()) == q.get("code_challenge")
        if not ok: return self.send(400, '{"error":"invalid_grant"}')
        now = int(time.time())
        claims = {"iss": ISSUER, "aud": CLIENT_ID, "sub": "sub-" + q["as"], "iat": now, "exp": now + 600, "nonce": q["nonce"], "email": q["as"] + "@example.com"}
        self.send(200, json.dumps({"access_token": "unused", "token_type": "Bearer", "id_token": sign(claims)}))

ThreadingHTTPServer(("127.0.0.1", PORT), H).serve_forever()
