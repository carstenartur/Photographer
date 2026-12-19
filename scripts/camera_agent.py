"""Plan focus sweeps offline or delegate them to a Photographer host."""
import argparse
import base64
import getpass
import http.client
import json
from pathlib import Path
from urllib.parse import quote, urlsplit
from uuid import UUID


def recipe(plan):
    if not isinstance(plan, dict) or set(plan) != {"operation", "frames", "focusStep", "settleTimeMs"}:
        raise ValueError("Expected only operation, frames, focusStep and settleTimeMs")
    if plan["operation"] != "focus-stack":
        raise ValueError("Only focus-stack is supported")
    for key, minimum, maximum in (("frames", 2, 1000), ("focusStep", -3, 3), ("settleTimeMs", 0, 10000)):
        if type(plan[key]) is not int or not minimum <= plan[key] <= maximum:
            raise ValueError(f"{key} must be an integer in {minimum}..{maximum}")
    if not plan["focusStep"]:
        raise ValueError("A focus sweep requires a nonzero focusStep")
    step = {"evOffset": 0, "focusStep": plan["focusStep"], "settleMillis": plan["settleTimeMs"]}
    return {"name": f"Agent sweep: {plan['frames']} x {plan['focusStep']:+d}",
            "steps": [step], "repeats": plan["frames"], "intervalMillis": 0,
            "rampEvPerRepeat": 0, "preferRaw": False}


def simulate(spec):
    step = spec["steps"][0]
    for frame in range(1, spec["repeats"] + 1):
        yield {"frame": frame, "focusStep": step["focusStep"],
               "earliestShutterMs": frame * step["settleMillis"]}


class Photographer:
    def __init__(self, origin, user):
        url = urlsplit(origin)
        if not url.hostname or url.username is not None or url.path not in ("", "/") or url.query or url.fragment:
            raise ValueError("Provide a Photographer origin without credentials or path")
        if url.scheme == "https":
            self.connection = http.client.HTTPSConnection(url.hostname, url.port, timeout=30)
        elif url.scheme == "http" and url.hostname in ("127.0.0.1", "::1"):
            self.connection = http.client.HTTPConnection(url.hostname, url.port, timeout=30)
        else:
            raise ValueError("Use HTTPS or HTTP on a loopback IP")
        if not user or ":" in user:
            raise ValueError("Provide a Photographer username without ':'")
        password = getpass.getpass("Photographer password: ")
        token = base64.b64encode(f"{user}:{password}".encode()).decode("ascii")
        self.headers = {"Authorization": f"Basic {token}", "Content-Type": "application/json"}

    def request(self, method, path, expected, data=None):
        try:
            self.connection.request(method, "/api/v1/capture-recipes" + path,
                                    json.dumps(data) if data is not None else None, self.headers)
            response = self.connection.getresponse()
            if response.status != expected:
                raise ValueError(f"Photographer returned HTTP {response.status} for {method} {path}")
            if expected != 204:
                return json.loads(response.read())
        finally:
            self.connection.close()

    def capabilities(self, camera):
        if not camera.strip() or len(camera) > 200 or camera in (".", "..") or "/" in camera or "\\" in camera:
            raise ValueError("Expected a camera profile ID without path separators (maximum 200 characters)")
        result = self.request("GET", f"/capabilities/{quote(camera, safe='')}", 200)
        if not isinstance(result, dict) or not isinstance(result.get("focus"), bool):
            raise ValueError("Photographer did not report relative focus support")
        return result

    def start(self, camera, spec):
        if not self.capabilities(camera)["focus"]:
            raise ValueError("This camera profile does not support relative focus")
        saved = self.request("POST", "", 201, spec)
        recipe_id = UUID(saved["id"])
        print(f"Saved recipe: {recipe_id}", flush=True)
        return self.request("POST", f"/{recipe_id}/runs", 202, {"cameraId": camera})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    preview = commands.add_parser("simulate", help="print timings without connecting to a camera")
    capabilities = commands.add_parser("capabilities", help="query camera controls without taking a picture")
    start = commands.add_parser("start", help="save a recipe and trigger a real capture sequence")
    status = commands.add_parser("status")
    cancel = commands.add_parser("cancel")
    for command in (capabilities, start, status, cancel):
        command.add_argument("--server", required=True)
        command.add_argument("--user", required=True)
    for command in (preview, start):
        command.add_argument("plan", type=Path)
    for command in (status, cancel):
        command.add_argument("run", type=UUID)
    for command in (capabilities, start):
        command.add_argument("--camera", required=True)
    args = parser.parse_args()
    try:
        if args.command in ("simulate", "start"):
            spec = recipe(json.loads(args.plan.read_text(encoding="utf-8")))
            if args.command == "simulate":
                print(json.dumps(list(simulate(spec)), indent=2))
                return
        client = Photographer(args.server, args.user)
        if args.command == "capabilities":
            print(json.dumps(client.capabilities(args.camera), indent=2))
            return
        if args.command == "start":
            result = client.start(args.camera, spec)
        elif args.command == "cancel":
            client.request("POST", f"/runs/{args.run}/cancel", 204)
            print("Cancellation requested; check status for the final outcome.")
            return
        else:
            result = client.request("GET", f"/runs/{args.run}", 200)
        print(json.dumps(result, indent=2))
        if result["status"] in ("FAILED", "INTERRUPTED"):
            raise SystemExit(1)
    except (OSError, EOFError, http.client.HTTPException, ValueError, KeyError, TypeError) as error:
        hint = " Check run history before retrying." if args.command == "start" else ""
        parser.exit(1, f"Camera agent: {error}.{hint}\n")


if __name__ == "__main__":
    main()
