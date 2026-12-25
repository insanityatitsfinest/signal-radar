import unittest, os, tempfile, json, threading
from urllib.request import Request, urlopen
from urllib.error import HTTPError
import collector as app

class Integration(unittest.TestCase):
    def test_storage(self):
        app.TOKEN="x"*40
        os.environ.pop("MQTT_HOST",None)
        with tempfile.TemporaryDirectory() as root:
            app.DB=root+"/test.db"
            app.init()
            server=app.ThreadingHTTPServer(("127.0.0.1",0),app.Handler)
            threading.Thread(target=server.serve_forever,daemon=True).start()
            try:
                def send(path,payload=None,auth=True):
                    req=Request("http://127.0.0.1:%d"%server.server_port+path,
                        json.dumps(payload).encode() if payload is not None else None,
                        {"Authorization":"Bearer "+app.TOKEN} if auth else {})
                    return urlopen(req,timeout=3)
                with self.assertRaises(HTTPError) as err: send("/data",auth=False)
                self.assertEqual(err.exception.code,401)
                data=dict(device="oneplus",temperature=30,battery=70,thermal=1,availableMiB=1024,connection="Wi-Fi",validated=True,powerSaver=False)
                with self.assertRaises(HTTPError) as err: send("/health",dict(data,extra="unsupported"))
                self.assertEqual(err.exception.code,400)
                self.assertEqual(send("/health",data).status,201)
                self.assertEqual(json.load(send("/data"))["history"][0]["device"],"oneplus")
                self.assertIn(b"Station overview",send("/").read())
            finally:
                server.shutdown()
                server.server_close()
