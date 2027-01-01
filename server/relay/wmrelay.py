#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
舞动TV 网页体感中继服务。

电视端(WSS 客户端)主动连进来 register(role=tv, code=6位配对码)；
手机网页(wss)连进来 join(role=phone, code=同码)；两者建立配对后，
任意一方的 JSON 帧原样转发给另一方。服务端不解析业务帧，只做管道。

- 监听 127.0.0.1:8899（由 OpenResty 在 /wmrelay 反代 wss）
- 一个 code 同时只绑定 1 台电视；新电视注册会踢掉旧电视
- 一个 code 可有多台手机？不：1 对 1（手机断线后重连可再绑）
- 由 WebSocket 心跳检测断线，待机不重复重连
"""
import asyncio
import os
import urllib.request
import json
import logging
import time

import websockets
from websockets.asyncio.server import serve

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("wmrelay")

PORT = 8899
POLICY_URL = os.environ["DTV_RELAY_POLICY_URL"]
enabled = False


def fetch_policy():
    with urllib.request.urlopen(POLICY_URL, timeout=5) as response:
        value = json.load(response)["relay_enabled"]
        if not isinstance(value, bool):
            raise ValueError("invalid relay status")
        return value


async def update_policy():
    global enabled
    if not POLICY_URL:
        return
    try:
        state = await asyncio.to_thread(fetch_policy)
    except Exception as error:
        log.warning("Relay policy unavailable (%s), keeping last state", type(error).__name__)
        return
    if enabled != state:
        enabled = state
        log.info("Relay enabled=%s", enabled)
        if not enabled:
            await asyncio.gather(*(ws.close(code=4003, reason="disabled") for ws in list(meta)),
                                 return_exceptions=True)

# code -> {"tv": ws|None, "phones": set(ws), "tv_seen": ts}
rooms = {}
# ws -> {"role":..., "code":..., "peer":...}
meta = {}


def now():
    return time.time()


async def send_json(ws, obj):
    try:
        await ws.send(json.dumps(obj, ensure_ascii=False))
        return True
    except Exception:
        return False


async def relay(ws, role, code):
    """把 ws 收到的帧转发给配对的对端。"""
    try:
        async for raw in ws:
            if not enabled:
                return
            meta[ws]["seen"] = now()
            # 业务帧：转发给对端
            room = rooms.get(code)
            if not room:
                continue
            if role == "phone":
                target = room.get("tv")
                if target is not None and target is not ws:
                    # 原样转发字符串，避免 JSON 重编码丢字段
                    try:
                        await target.send(raw)
                    except Exception:
                        pass
            elif role == "tv":
                for phone in list(room.get("phones", ())):
                    if phone is not ws:
                        try:
                            await phone.send(raw)
                        except Exception:
                            pass
    except websockets.ConnectionClosed:
        pass
    except Exception as e:
        log.warning("relay err %s: %s", role, e)


async def handler(ws):
    ws_code = None
    role = None
    try:
        if not enabled:
            await ws.close(code=4003, reason="disabled")
            return
        # 首帧必须是 register/join
        raw = await asyncio.wait_for(ws.recv(), timeout=15)
        try:
            hello = json.loads(raw)
        except Exception:
            await ws.close()
            return
        if not enabled:
            await ws.close(code=4003, reason="disabled")
            return
        t = hello.get("t", "")
        code = str(hello.get("code", ""))[:6]
        if t not in ("register", "join") or not code.isdigit():
            await ws.close()
            return
        role = "tv" if t == "register" else "phone"
        ws_code = code
        room = rooms.setdefault(code, {"tv": None, "phones": set()})

        if role == "tv":
            old = room.get("tv")
            room["tv"] = ws
            if old is not None and old is not ws:
                try:
                    await old.close(code=4001, reason="replaced")
                except Exception:
                    pass
            if not enabled or room.get("tv") is not ws:
                await ws.close()
                return
            meta[ws] = {"role": role, "code": code, "seen": now()}
            log.info("TV registered code=%s", code)
            await send_json(ws, {"t": "registered", "role": "tv", "code": code,
                                 "phones": len(room["phones"])})
            # 通知手机：电视上线了
            for p in list(room["phones"]):
                await send_json(p, {"t": "peer", "role": "tv", "online": True})
        else:
            room["phones"].add(ws)
            meta[ws] = {"role": role, "code": code, "seen": now()}
            log.info("PHONE joined code=%s (phones=%d)", code, len(room["phones"]))
            tv_online = room.get("tv") is not None
            await send_json(ws, {"t": "joined", "role": "phone", "code": code,
                                 "tv": tv_online})
            if tv_online:
                await send_json(room["tv"], {"t": "peer", "role": "phone", "online": True})

        await relay(ws, role, code)
    except asyncio.TimeoutError:
        log.warning("handshake timeout")
    except Exception as e:
        log.warning("handler err: %s", e)
    finally:
        if ws_code:
            room = rooms.get(ws_code)
            if room:
                if role == "tv" and room.get("tv") is ws:
                    room["tv"] = None
                    for p in list(room["phones"]):
                        await send_json(p, {"t": "peer", "role": "tv", "online": False})
                elif role == "phone":
                    room["phones"].discard(ws)
                    if not room["phones"] and room.get("tv") is not None:
                        await send_json(room["tv"], {"t": "peer", "role": "phone", "online": False})
                # 房间空了就删
                if room.get("tv") is None and not room.get("phones"):
                    rooms.pop(ws_code, None)
        meta.pop(ws, None)
        log.info("disconnected role=%s code=%s", role, ws_code)


async def janitor():
    # WebSocket ping/pong already detects dead transports, including idle TVs.
    while True:
        await asyncio.sleep(15)
        await update_policy()


async def main():
    await update_policy()
    log.info("wmrelay listening on port %d", PORT)
    async with serve(handler, os.getenv("DTV_RELAY_BIND","127.0.0.1"), PORT, ping_interval=25, ping_timeout=20,
                     max_size=2**22) as server:
        await janitor()


if __name__ == "__main__":
    asyncio.run(main())
