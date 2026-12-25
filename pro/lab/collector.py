"""Private SignalRadar collector. Terminate HTTPS at a trusted reverse proxy."""
import hmac, json, math, os, re, sqlite3, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from contextlib import closing

TOKEN = os.environ.get("RADAR_TOKEN", "")
DB = os.environ.get("RADAR_DB", "/data/radar.sqlite")
ROOT = Path(__file__).resolve().parent

def validate(d):
    if not isinstance(d, dict) or set(d) != set("device battery temperature thermal availableMiB connection validated powerSaver".split()):
        raise ValueError("fields")
    if not re.fullmatch("[a-zA-Z0-9_-]{1,32}", d["device"]):
        raise ValueError("alias")
    for k, low, high in [("battery",0,100),("temperature",-50,120),("thermal",0,6),("availableMiB",0,1000000)]:
        if type(d[k]) not in (int,float) or not low <= d[k] <= high:
            raise ValueError(k)
    if d["connection"] not in ("Wi-Fi","VPN","Mobile","Ethernet","Other","Offline"):
        raise ValueError("transport")
    if not all(type(d[k]) is bool for k in ("powerSaver","validated")):
        raise ValueError("flags")

def init():
    if len(TOKEN)<32 or not TOKEN.isascii():
        raise RuntimeError("Set RADAR_TOKEN to a random ASCII secret of at least 32 characters")
    with closing(sqlite3.connect(DB)) as con:
        con.execute("CREATE TABLE IF NOT EXISTS readings (id INTEGER PRIMARY KEY, ts INTEGER, alias TEXT, body TEXT)")
        con.execute("CREATE INDEX IF NOT EXISTS timeline ON readings(alias,id)")
        con.commit()

def relay(d):
    if not os.getenv("MQTT_HOST"):
        return
    import paho.mqtt.publish as publish
    args={"hostname":os.environ["MQTT_HOST"],"port":int(os.getenv("MQTT_PORT","8883")),"tls":{}}
    if os.getenv("MQTT_USER"):
        args["auth"]={"username":os.environ["MQTT_USER"],"password":os.environ["MQTT_PASSWORD"]}
    publish.single("signalradar/"+d["device"]+"/health",json.dumps(d),qos=1,retain=True,**args)

class Handler(BaseHTTPRequestHandler):
    def reply(self, code, payload, mime="application/json"):
        data=payload if isinstance(payload,bytes) else json.dumps(payload).encode()
        self.send_response(code)
        self.send_header("Content-Type",mime)
        self.send_header("Content-Length",str(len(data)))
        self.send_header("Cache-Control","no-store")
        self.send_header("X-Content-Type-Options","nosniff")
        self.send_header("Content-Security-Policy","default-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; frame-ancestors 'none'")
        self.end_headers()
        self.wfile.write(data)
    def authorized(self):
        return hmac.compare_digest(self.headers.get("Authorization","").encode(), ("Bearer "+TOKEN).encode())
    def do_GET(self):
        if self.path=="/":
            return self.reply(200,(ROOT/"index.html").read_bytes(),"text/html; charset=utf-8")
        if not self.authorized():
            return self.reply(401,{})
        if self.path!="/data":
            return self.reply(404,{})
        with closing(sqlite3.connect(DB)) as con:
            history=[dict(json.loads(body),received=ts) for ts,body in con.execute("SELECT ts,body FROM readings ORDER BY id DESC LIMIT 1000")]
        containers=[]
        stats=Path(DB).parent/"docker.jsonl"
        if stats.is_file() and stats.stat().st_size<512000 and time.time()-stats.stat().st_mtime<300:
            try:
                for line in stats.read_text(encoding="utf-8-sig").splitlines():
                    item=json.loads(line)
                    containers.append([item[k] for k in ("Name","CPUPerc","MemUsage")])
            except (KeyError,ValueError,TypeError):
                containers=[]
        self.reply(200,{"history":history,"containers":containers})
    def do_POST(self):
        if not self.authorized():
            return self.reply(401,{})
        if self.path!="/health":
            return self.reply(404,{})
        try:
            n=int(self.headers.get("Content-Length","0"))
            if not 0<n<=4096:
                raise ValueError()
            d=json.loads(self.rfile.read(n))
            validate(d)
        except (ValueError,TypeError,RecursionError):
            return self.reply(400,{})
        now=int(time.time())
        with closing(sqlite3.connect(DB)) as con:
            con.execute("INSERT INTO readings(ts,alias,body) VALUES(?,?,?)",(now,d["device"],json.dumps(d)))
            con.execute("DELETE FROM readings WHERE ts < ?",(now-30*86400,))
            con.commit()
        self.reply(201,{"stored":True})
        try:
            relay(d)
        except Exception:
            print("MQTT publish failed. Reading remains in SQLite.",flush=True)

if __name__=="__main__":
    init()
    ThreadingHTTPServer(("0.0.0.0",8080),Handler).serve_forever()
