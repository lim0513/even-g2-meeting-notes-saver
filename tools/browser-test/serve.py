# 给模拟器里的 Chrome 提供测试页，并把页面 POST 回来的结果写进 report-<名字>.json。
# 用法见 README 的「在模拟器的浏览器里验证」。
import http.server
import os
import sys

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
HERE = os.path.dirname(os.path.abspath(__file__))


class Handler(http.server.SimpleHTTPRequestHandler):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=HERE, **kwargs)

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        # /report/<名字> -> report-<名字>.json：每个测试页写自己的文件，浏览器恢复旧标签页时不会串
        name = "".join(c for c in self.path.rsplit("/", 1)[-1] if c.isalnum() or c == "-") or "default"
        with open(os.path.join(HERE, "report-" + name + ".json"), "wb") as f:
            f.write(body)
        self.send_response(200)
        self.end_headers()


http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
