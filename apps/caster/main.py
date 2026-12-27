# ============================================================================
# EDCBook Caster 1.2.1 — 投屏客户端 WebSocket 协议说明
# ============================================================================
#
# 【相对 1.1 的变化】
#   - 1.2.1 要求模式 ACK 匹配事务号，鼠标反控需在电脑上主动开启。
#   - mode 消息新增 disableDoubleClick / disableLongPress 两个可选字段，
#     可让服务端把双击、长按手势改为转发给客户端处理。
#   - 服务端 → 客户端新增 double_click / long_press / pinch 三类事件。
#   - 客户端收到 double_click 后执行全刷，收到 long_press 后主动断开连接，
#     收到 pinch 后调整截图框缩放。
#   - 与 1.1 服务端保持兼容：新增字段缺省为 false，旧服务端可继续完成基础投屏。
#
# 【连接方式】
#   - 协议：WebSocket (ws://)，不使用 TLS
#   - 端口：80
#   - 地址：ws://<设备IP>:80/ 或 ws://EDCBook.Local:80/
#           设备需先连接 WiFi STA 模式；支持 mDNS 域名 "edcbook.local"
#   - 服务端：ESP32-S3（WebSocketsServer，最大 1 个客户端连接）
#   - 客户端：本程序（Python websockets 库，asyncio 驱动）
#   - 心跳：服务端 enableHeartbeat(5000ms 间隔, 1000ms 超时, 2 次重试)
#           客户端 ping_interval=5s, ping_timeout=3s
#
# 【交互流程】
#   1. 客户端连接成功后，首先发送 TEXT 消息：模式设置（mode）
#   2. 服务端收到 mode 消息后切换到投屏页面，回复 ACK（TEXT）
#   3. 客户端开始截屏-编码-发送循环：
#      - 截取屏幕画面 → 量化为 e-ink 灰度 → 与参考帧差分编码
#      - 以 BINARY 消息发送差分帧数据（带 4 字节命令字头）
#   4. 服务端收到 BINARY 帧后立即回复 ACK（TEXT），然后解码并刷屏
#   5. 客户端收到 ACK 后更新本地参考帧，继续发送下一帧
#   6. 服务端可向客户端发送 click/swipe/double_click/long_press/pinch 事件（TEXT）
#   7. 客户端断开时，服务端自动切回目录页面
#
# ============================================================================
# 【消息类型一览】
# ============================================================================
#
# ---- 客户端 → 服务端 ----
#
#   1) TEXT: 模式设置消息
#      格式: JSON
#      {
#        "type": "mode",               // 消息类型，固定 "mode"
#        "mode": <int>,                // 渲染模式: 0=文字模式(TEXT), 1=视频模式(VIDEO)
#        "seq":  <int>,                // 事务号(16bit)，用于 ACK 匹配
#        "disableDoubleClick": <bool>, // (可选) true=禁用服务端双击自带行为，改为转发给客户端
#        "disableLongPress":   <bool>  // (可选) true=禁用服务端长按自带行为，改为转发给客户端
#      }
#      说明: 连接后首次发送，或用户切换模式时发送。
#            disableDoubleClick/disableLongPress 缺省为 false（兼容 1.1 服务端）。
#            mode 0 文字模式：3 级灰度(黑/灰/白)，每像素 2bit 编码，画质更高
#            mode 1 视频模式：2 级灰度(黑/白)，每像素 1bit 编码，数据量更小更快
#
#   2) BINARY: 差分帧数据
#      结构: [命令字头 4字节] + [差分负载]
#
#      命令字头 (4 bytes, 小端序):
#      ┌──────────────────────────────────────────────────────────────┐
#      │ Byte 0-1 (uint16 LE): seq — 事务号 (0~65535 循环)           │
#      │ Byte 2, bit[1:0]:     diff_base — 差分基准                  │
#      │                       0 = DIFF_FROM_LAST  (与上一帧差分)     │
#      │                       1 = DIFF_FROM_WHITE (与全白帧差分)     │
#      │                       2 = DIFF_FROM_BLACK (与全黑帧差分)     │
#      │ Byte 2, bit[2]:       full_refresh — 全刷标志               │
#      │                       1 = 本帧需要全刷(清除残影)             │
#      │ Byte 2, bit[3]:       status_req — 状态请求标志             │
#      │                       1 = 请求服务端在 ACK 中携带电量信息    │
#      │ Byte 2, bit[7:4]:     预留 (0)                              │
#      │ Byte 3:               预留 (0)                              │
#      └──────────────────────────────────────────────────────────────┘
#
#      差分负载 = [变化位图 bitmap] + [变化像素数据 data]
#
#      变化位图 (bitmap):
#        - 屏幕像素按列优先(转置+翻转)排列后，按组分割：
#          mode 0: 每组 4 像素 → 总组数 = 540×960/4 = 129600
#          mode 1: 每组 8 像素 → 总组数 = 540×960/8 = 64800
#        - 位图长度 = ceil(总组数 / 8) 字节
#          mode 0: 16200 字节
#          mode 1: 8100 字节
#        - 每 bit 对应一个组: 1=该组有变化(数据在后续 data 中), 0=无变化
#        - bit 排列: 每字节 MSB 优先 (bit7 对应最先的组)
#
#      变化像素数据 (data):
#        仅包含 bitmap 中标记为 1 的组的像素值，按顺序紧密排列。
#
#        mode 0 (文字模式) 编码:
#          每组 4 像素，每像素 2bit，打包为 1 字节:
#          [p0(2bit)] [p1(2bit)] [p2(2bit)] [p3(2bit)]  (高位在前)
#          2bit 值:  0 → 黑(像素值0), 1 → 灰(像素值6), 2 → 白(像素值15)
#          即: byte = (enc[0]<<6) | (enc[1]<<4) | (enc[2]<<2) | enc[3]
#
#        mode 1 (视频模式) 编码:
#          每组 8 像素，每像素 1bit，打包为 1 字节:
#          bit=1 → 白(像素值15), bit=0 → 黑(像素值0)
#          MSB 优先 (numpy packbits big-endian)
#
# ---- 服务端 → 客户端 ----
#
#   1) TEXT: ACK 确认
#      格式: JSON
#      {
#        "type": "ack",          // 消息类型，固定 "ack"
#        "seq":  <int>,          // 确认的事务号，与请求中的 seq 对应
#        "bat":  <int>,          // (可选) 电池电量百分比 0~100
#        "chg":  <int>           // (可选) 充电状态: 1=正在充电, 0=未充电
#      }
#      说明: bat/chg 字段仅在请求中 status_req=1 时携带。
#            客户端收到 ACK 后才更新本地参考帧并发送下一帧。
#            ACK 超时(1s)时，下一帧强制使用关键帧(diff_from_white/black)。
#
#   2) TEXT: 点击事件
#      格式: JSON
#      {
#        "type":  "click",       // 消息类型，固定 "click"
#        "x":     <int>,         // 点击 x 坐标 (0~539, 屏幕逻辑坐标)
#        "y":     <int>          // 点击 y 坐标 (0~959, 屏幕逻辑坐标)
#      }
#      说明: 服务端触摸屏被点击时发送，客户端将坐标映射到截屏区域后模拟鼠标点击。
#
#   3) TEXT: 滑动事件
#      格式: JSON
#      {
#        "type":     "swipe",    // 消息类型，固定 "swipe"
#        "startX":   <int>,      // 滑动起点 x (0~539)
#        "startY":   <int>,      // 滑动起点 y (0~959)
#        "endX":     <int>,      // 滑动终点 x (0~539)
#        "endY":     <int>,      // 滑动终点 y (0~959)
#        "duration": <int>       // 滑动持续时间(毫秒)，从触摸开始到结束
#      }
#      说明: 服务端触摸屏滑动时发送，客户端将坐标差映射后模拟鼠标滚轮。
#            duration 用于计算滑动速度，实现惯性滚动效果。
#
#   4) TEXT: 双击事件（仅在 disableDoubleClick=true 时发送）
#      格式: JSON
#      {
#        "type":  "double_click",// 消息类型，固定 "double_click"
#        "x":     <int>,         // 双击 x 坐标 (0~539)
#        "y":     <int>          // 双击 y 坐标 (0~959)
#      }
#      说明: 服务端接管双击手势并转发。本客户端收到后执行全刷操作（与全刷按钮等效）。
#            客户端亦可自定义此事件的行为。
#
#   5) TEXT: 长按事件（仅在 disableLongPress=true 时发送）
#      格式: JSON
#      {
#        "type":  "long_press",  // 消息类型，固定 "long_press"
#        "x":     <int>,         // 长按 x 坐标 (0~539)
#        "y":     <int>          // 长按 y 坐标 (0~959)
#      }
#      说明: 服务端接管长按(2秒)手势并转发。本客户端收到后执行断开连接操作。
#            客户端亦可自定义此事件的行为。
#
#   6) TEXT: 缩放事件
#      格式: JSON
#      {
#        "type":      "pinch",   // 消息类型，固定 "pinch"
#        "x":         <int>,     // 手势中心 x 坐标 (0~539)
#        "y":         <int>,     // 手势中心 y 坐标 (0~959)
#        "direction": <str>      // 缩放方向: "in"=缩小, "out"=放大
#      }
#      说明: 服务端检测到双指捏合/张开手势时发送。
#            x/y 为手势中心点，客户端可据此做锚点缩放。
#            本客户端收到后调整截图框大小，实现截屏区域的缩放。
#
# ============================================================================
# 【屏幕参数】
#   - 分辨率: 540 × 960 像素 (宽 × 高)
#   - 色深: 4bit/pixel (e-ink 16 级灰度，实际仅使用 0/6/15 三个灰度值)
#   - 帧缓冲: 540×960/2 = 259200 字节 (2 像素共 1 字节)
#   - 像素排列: 列优先存储 (数据按列从左到右、每列从下到上排列)
#     客户端做 .T[::-1] 转换 (转置后上下翻转) 以匹配帧缓冲布局
#
# 【关键帧与增量帧策略】
#   - 正常发送: best_diff() 在 diff_from_last / diff_from_white / diff_from_black
#     三种差分中选数据量最小的，减少传输量
#   - 关键帧: 连接后首帧、ACK 超时后的下一帧使用 forced_diff()
#     (仅在 white/black 参考帧中选择，不依赖上一帧)
#   - 全刷: 用户点击 ⟳ 按钮或收到 double_click 事件时，发送带 full_refresh=1 的帧
#     服务端收到后执行全刷新以消除 e-ink 残影
#
# 【状态查询】
#   - 每发送 100 帧自动在命令字中置 status_req=1
#   - 全刷帧也会置 status_req=1
#   - 服务端在 ACK 中附带 bat(电量) 和 chg(充电状态)
#
# ============================================================================

import asyncio
import json
import os
import queue
import re
import socket
import struct
import sys
import threading
import time
import tkinter as tk

import numpy as np
from PIL import Image
from mss import mss
from pynput.mouse import Controller, Button
from websockets.asyncio.client import connect

VERSION = "1.2.1"
MODE_TIMEOUT = 2.0

# 命令字常量
CMD_HEADER_SIZE = 4
DIFF_FROM_LAST  = 0
DIFF_FROM_WHITE = 1
DIFF_FROM_BLACK = 2


class ScreenProcessor:
    def __init__(self, w=540, h=960):
        self.w, self.h = w, h
        self.thresh = 10
        self.last = np.full((h, w), 15, np.uint8)
        # 预生成全白/全黑参考帧
        self._white_frame = np.full((h, w), 15, np.uint8)
        self._black_frame = np.full((h, w), 0, np.uint8)
        # 优化2: BILINEAR 替代 LANCZOS，e-ink 3色场景差异极小但快 3-5 倍
        self.resample = getattr(Image, 'Resampling', Image).BILINEAR

        # mode 0 (文字): 4像素一组 (每像素2bit编码)
        groups_4 = w * h // 4
        self.byte_idx_4 = np.arange(groups_4) // 8
        self.bit_idx_4 = 7 - np.arange(groups_4) % 8
        self.bitmap_len_4 = (groups_4 + 7) // 8

        # mode 1 (视频): 8像素一组 (每像素1bit编码)
        groups_8 = w * h // 8
        self.byte_idx_8 = np.arange(groups_8) // 8
        self.bit_idx_8 = 7 - np.arange(groups_8) % 8
        self.bitmap_len_8 = (groups_8 + 7) // 8

        self._work_buffer = np.empty(h * w, np.uint8)
        self._last_buffer = np.empty(h * w, np.uint8)
        # 确保能被8整除（4和8的最小公倍数）
        self._pad_len = -(h * w % -8)
        self.last_lock = threading.Lock()

        # 优化3: mss 实例延迟创建，在首次 capture 的线程中初始化（mss 非线程安全）
        self._sct = None
        self._sct_thread_id = None
        # 预计算 bayer 抖动矩阵（避免每帧重复创建）
        bayer = np.array([[0, 8, 2, 10], [12, 4, 14, 6], [3, 11, 1, 9], [15, 7, 13, 5]], np.uint8)
        self._dither = bayer[np.arange(h)[:, None] % 4, np.arange(w)[None, :] % 4]

    def reset_last_to_white(self):
        with self.last_lock:
            self.last = np.full((self.h, self.w), 15, np.uint8)

    def capture(self, region):
        try:
            x0, y0, x1, y1 = region
            if x1 <= x0 or y1 <= y0:
                return None

            tid = threading.get_ident()
            if self._sct is None or self._sct_thread_id != tid:
                if self._sct is not None:
                    try:
                        self._sct.close()
                    except:
                        pass
                self._sct = mss()
                self._sct_thread_id = tid

            img = self._sct.grab({
                "top": y0,
                "left": x0,
                "width": x1 - x0,
                "height": y1 - y0
            })
            arr = np.frombuffer(img.bgra, np.uint8).reshape(img.height, img.width, 4)[..., [2, 1, 0]]

            if (x1 - x0) / (y1 - y0) > 1:
                arr = np.rot90(arr, k=-1)

            return arr
        except Exception as e:
            print(f"[截屏] 异常: {e}")
            self._sct = None
            self._sct_thread_id = None
            return None

    def quantize(self, img, mode):
        q = np.array(Image.fromarray(img).resize((self.w, self.h), self.resample).convert('L'), np.uint8)
        dither = self._dither

        if mode == 0:
            out = np.empty_like(q)
            out[q < 100] = 0
            out[(q >= 100) & (q < 180)] = 6
            out[q >= 180] = 15
            return out
        elif mode == 1:
            q64 = q // 4
            out = np.empty_like(q64, np.uint8)
            out[q64 <= 7] = 0
            out[q64 >= 56] = 15
            mask = (q64 > 7) & (q64 < 56)
            out[mask] = np.where(((q64[mask] - 7) // 3) > dither[mask], 15, 0)
            return out

    def diff(self, cur, mode=0, ref_frame=None):
        """计算当前帧与参考帧的差分数据。ref_frame 为 None 时使用 self.last"""
        if ref_frame is None:
            with self.last_lock:
                cur_view = cur.T[::-1]
                last_view = self.last.T[::-1]
                cur_flat = np.frombuffer(cur_view.tobytes(), np.uint8)
                last_flat = np.frombuffer(last_view.tobytes(), np.uint8)
        else:
            cur_view = cur.T[::-1]
            ref_view = ref_frame.T[::-1]
            cur_flat = np.frombuffer(cur_view.tobytes(), np.uint8)
            last_flat = np.frombuffer(ref_view.tobytes(), np.uint8)

        if mode == 1:
            group_size = 8
            byte_idx = self.byte_idx_8
            bit_idx = self.bit_idx_8
            bitmap_len = self.bitmap_len_8
        else:
            group_size = 4
            byte_idx = self.byte_idx_4
            bit_idx = self.bit_idx_4
            bitmap_len = self.bitmap_len_4

        cur_padded = np.pad(cur_flat, (0, self._pad_len))
        last_padded = np.pad(last_flat, (0, self._pad_len))
        cur_g = cur_padded.reshape(-1, group_size)
        last_g = last_padded.reshape(-1, group_size)

        mask = ~np.all(cur_g == last_g, 1)
        cnt = mask.sum()

        if 0 < cnt < len(mask):
            bmp = np.zeros(bitmap_len, np.uint8)
            np.add.at(bmp, byte_idx[mask], 1 << bit_idx[mask])
            bmp = bmp.tobytes()
        elif cnt == len(mask):
            bmp = b'\xFF' * bitmap_len
        else:
            bmp = b'\x00' * bitmap_len

        data = b''
        if cnt:
            pixels = cur_g[mask]

            if mode == 1:
                bits = (pixels == 15).astype(np.uint8)
                data = np.packbits(bits.reshape(-1), bitorder='big').tobytes()
            else:
                enc = np.zeros_like(pixels, np.uint8)
                enc[pixels == 6] = 1
                enc[pixels == 15] = 2
                data = ((enc[:, 0] << 6) | (enc[:, 1] << 4) |
                        (enc[:, 2] << 2) | enc[:, 3]).tobytes()

        return bmp + data, cnt

    def update_last_frame(self, frame):
        with self.last_lock:
            self.last = frame

    def best_diff(self, cur, mode):
        """在 diff_from_last / diff_from_white / diff_from_black 中选数据量最小的"""
        data_last, cnt_last = self.diff(cur, mode, ref_frame=None)
        data_white, cnt_white = self.diff(cur, mode, ref_frame=self._white_frame)
        data_black, cnt_black = self.diff(cur, mode, ref_frame=self._black_frame)

        candidates = [
            (DIFF_FROM_LAST,  data_last,  len(data_last)),
            (DIFF_FROM_WHITE, data_white, len(data_white)),
            (DIFF_FROM_BLACK, data_black, len(data_black)),
        ]
        best = min(candidates, key=lambda x: x[2])
        return best[0], best[1], cnt_last

    def forced_diff(self, cur, mode):
        """强制使用全白或全黑差分（第一帧/ack超时），选数据量较小的"""
        data_white, _ = self.diff(cur, mode, ref_frame=self._white_frame)
        data_black, _ = self.diff(cur, mode, ref_frame=self._black_frame)

        if len(data_white) <= len(data_black):
            return DIFF_FROM_WHITE, data_white
        else:
            return DIFF_FROM_BLACK, data_black

    def scale_coords(self, x_client, y_client, region):
        if not region:
            return round(x_client), round(y_client)

        x0, y0, x1, y1 = region
        region_w, region_h = x1 - x0, y1 - y0

        if region_w / region_h > 1:
            screen_x = x0 + y_client * region_w / self.h
            screen_y = y0 + (self.w - 1 - x_client) * region_h / self.w
            return round(screen_x), round(screen_y)

        return round(x0 + x_client * region_w / self.w), round(y0 + y_client * region_h / self.h)


class App:
    def __init__(self):
        try:
            import ctypes
            ctypes.windll.user32.SetProcessDPIAware()
        except:
            pass

        self.w, self.h, self.scale = 9, 16, 50
        self.target_w, self.target_h = 540, 960
        self.border, self.pad, self.status_h = 6, 5, 30
        self.canvas_w = self.w * self.scale + 2 * self.border
        self.canvas_h = self.h * self.scale + 2 * self.border

        self.running, self._closing = True, False
        self.ws = None           # 当前WebSocket连接
        self.connected = False   # 连接状态
        self.lock = threading.Lock()

        self.proc = ScreenProcessor(self.target_w, self.target_h)
        self.loop = None         # asyncio event loop
        self.mouse = Controller()

        self.capture_lock = threading.Lock()
        self.mode, self.is_capturing = 0, False
        self._monitor_thread = None

        # 事务号计数器（16bit循环）
        self._seq_counter = 0
        self._seq_lock = threading.Lock()
        self._pending_seq = None
        self._force_keyframe = True
        self._frame_send_count = 0

        # 设备状态信息
        self.device_battery = -1
        self.device_charging = False

        self._mode_task = None
        self._mode_seq = None
        self._mode_ack = None
        self._disconnect_reason = ""

        # sender 相关
        self._async_sender_trigger = None
        self._async_ack_event = None
        self._frame_lock = threading.Lock()
        self._pending_frame = None

        self.sender_active = False
        self.last_valid_region = None

        self.fps_timestamps = []
        self.monitor_interval = 0.01

        self._init_gui()
        self.gui_queue = queue.Queue()
        self.root.after(100, self._process_queue)

        # 启动 asyncio event loop 线程
        self._start_event_loop()

    def _init_gui(self):
        self.root = tk.Tk()
        self.root.title(f"EDCBook Caster {VERSION}")
        self.root.attributes('-topmost', True)
        # 使用极端色值作为透明色，避免与正常UI元素冲突导致点击穿透/焦点丢失
        self._transparent_color = '#010101'
        self.root.wm_attributes('-transparentcolor', self._transparent_color)
        self.root.configure(bg='SystemButtonFace')
        self.root.minsize(200, self.status_h + 100)

        self.fps_var = tk.StringVar(value="FPS: 0")
        self.addr_var = tk.StringVar(value="edcbook.local")
        self.conn_status_var = tk.StringVar(value="Disconnected")
        self.bat_var = tk.StringVar(value="")
        self.mode_var = tk.IntVar(value=0)
        self.control_var = tk.BooleanVar(value=False)

        self.root.columnconfigure(0, weight=1)
        self.root.rowconfigure(0, weight=1)

        self.canvas = tk.Canvas(
            self.root,
            bg=self._transparent_color,
            highlightbackground='black',
            highlightthickness=self.border
        )
        self.canvas.grid(row=0, column=0, sticky='nsew', padx=self.pad, pady=self.pad)

        # 状态栏容器
        _bg = 'SystemButtonFace'
        status_container = tk.Frame(self.root, bg=_bg)
        status_container.grid(row=1, column=0, sticky='ew')

        # 第一排：地址输入 + 连接/全刷按钮（左） | 模式选择（右）
        row1 = tk.Frame(status_container, bg=_bg)
        row1.pack(fill=tk.X, padx=4, pady=4)

        tk.Label(row1, text="ws://", font=('', 9), bg=_bg).pack(side=tk.LEFT)

        self.addr_entry = tk.Entry(row1, textvariable=self.addr_var, font=('', 11), width=18,
                                    bg='#FEFEFE', fg='black', insertbackground='black',
                                    relief=tk.SUNKEN, bd=1)
        self.addr_entry.pack(side=tk.LEFT, padx=(0, 2), ipady=4)

        tk.Label(row1, text=":80", font=('', 9), bg=_bg).pack(side=tk.LEFT)

        # 连接按钮：▶ 播放 / ■ 停止
        self.conn_btn = tk.Button(row1, text='▶', font=('', 12),
                                  width=3, command=self._on_connect_btn,
                                  bg='#D0D0D0', activebackground='#B0B0B0',
                                  relief=tk.RAISED, bd=2)
        self.conn_btn.pack(side=tk.LEFT, padx=(6, 2))

        # 全刷按钮：⟳ 刷新图标
        self.refresh_btn = tk.Button(row1, text='⟳', font=('', 12),
                                     width=3, command=self._on_refresh_btn,
                                     bg='#D0D0D0', activebackground='#B0B0B0',
                                     relief=tk.RAISED, bd=2, state='disabled')
        self.refresh_btn.pack(side=tk.LEFT, padx=(0, 4))

        # 右侧：模式选择
        mode_frame = tk.Frame(row1, bg=_bg)
        mode_frame.pack(side=tk.RIGHT, padx=(0, 2))
        for val, label in [(0, "TEXT"), (1, "VIDEO")]:
            rb = tk.Radiobutton(mode_frame, text=label, variable=self.mode_var, value=val,
                                font=('', 9), bg='#D0D0D0', indicatoron=0,
                                selectcolor='#A0A0A0', padx=6, pady=0,
                                command=self._on_mode_changed)
            rb.pack(side=tk.LEFT, padx=1)

        # 第二排：状态信息（左） + FPS + 电量 + 状态灯（右）
        row2 = tk.Frame(status_container, relief=tk.SUNKEN, bd=1, bg=_bg, height=26)
        row2.pack(fill=tk.X)
        row2.pack_propagate(False)

        # 左侧：连接状态提示
        self.conn_status_label = tk.Label(row2, textvariable=self.conn_status_var,
                                          font=('', 9), bg=_bg, fg='#555555')
        self.conn_status_label.pack(side=tk.LEFT, padx=(8, 0))
        tk.Checkbutton(row2, text="鼠标反控", variable=self.control_var, bg=_bg,
                       font=('', 9)).pack(side=tk.LEFT, padx=6)

        # 右侧：FPS + 电量 + 状态灯
        status_right = tk.Frame(row2, bg=_bg)
        status_right.pack(side=tk.RIGHT, padx=(0, 8), pady=1)

        tk.Label(status_right, textvariable=self.fps_var, font=('', 9),
                 bg=_bg, width=10, anchor='e').pack(side=tk.LEFT, padx=(0, 4))

        tk.Label(status_right, textvariable=self.bat_var, font=('', 9),
                 bg=_bg, anchor='e').pack(side=tk.LEFT, padx=(0, 6))

        self.status_canvas = tk.Canvas(status_right, width=14, height=14,
                                       bg=_bg, highlightthickness=0)
        self.status_canvas.pack(side=tk.LEFT)
        self.status_light = self.status_canvas.create_oval(1, 1, 13, 13, fill='#666666')

        self.root.protocol("WM_DELETE_WINDOW", self.close)
        self.root.geometry(
            f"{self.canvas_w + 2 * self.pad}x{self.canvas_h + 2 * self.pad + 72}+100+100"
        )

        # 修复焦点问题：Canvas透明穿透会导致窗口失焦，
        # 再次点击状态栏区域时第一次点击被系统消耗于重新激活窗口，
        # Entry 等控件收不到实际的点击事件。
        # 解决：监听窗口激活事件，若鼠标位于Entry区域则自动聚焦。
        def _on_window_activate(event):
            try:
                mx = self.root.winfo_pointerx() - self.root.winfo_rootx()
                my = self.root.winfo_pointery() - self.root.winfo_rooty()
                widget = self.root.winfo_containing(
                    self.root.winfo_pointerx(), self.root.winfo_pointery())
                if widget is self.addr_entry:
                    self.addr_entry.focus_set()
            except:
                pass
        self.root.bind('<FocusIn>', _on_window_activate)

        # Entry 点击时强制获取焦点并定位光标
        def _on_entry_click(event):
            self.addr_entry.focus_set()
            # 将光标定位到点击位置
            self.addr_entry.icursor(self.addr_entry.index(f"@{event.x}"))
        self.addr_entry.bind('<Button-1>', _on_entry_click)

    def _process_queue(self):
        try:
            while True:
                item = self.gui_queue.get_nowait()
                if not self._closing and item:
                    if callable(item):
                        item()
                    elif isinstance(item, tuple) and len(item) >= 1:
                        func = item[0]
                        args = item[1] if len(item) > 1 else ()
                        kwargs = item[2] if len(item) > 2 else {}
                        if not isinstance(args, tuple):
                            args = (args,)
                        func(*args, **kwargs)
        except queue.Empty:
            pass
        except Exception as e:
            print(f"[GUI队列] 异常: {e}")

        if not self._closing:
            self.root.after(100, self._process_queue)

    def _start_event_loop(self):
        """启动 asyncio event loop 线程"""
        def run():
            try:
                self.loop = asyncio.new_event_loop()
                asyncio.set_event_loop(self.loop)

                # 初始化 asyncio.Event
                self._async_sender_trigger = asyncio.Event()
                self._async_ack_event = asyncio.Event()
                self._frame_tx = asyncio.Lock()

                self.loop.run_forever()
            except Exception as e:
                if not self._closing:
                    print(f"[EventLoop] 异常: {e}")
            finally:
                try:
                    self.loop.close()
                except:
                    pass

        threading.Thread(target=run, daemon=True).start()

        # 等待 event loop 就绪
        while self.loop is None or not self.loop.is_running():
            time.sleep(0.01)

    # ---- 连接管理 ----

    def _on_connect_btn(self):
        """连接/断开按钮回调"""
        if self.connected:
            # 断开
            self._do_disconnect()
        else:
            # 连接
            self._do_connect()

    def _resolve_mdns(self, hostname, timeout=3.0):
        """手动发送 mDNS 查询解析 .local 主机名，返回 IP 字符串或 None"""
        import select
        name = hostname.rstrip('.')
        if not name.endswith('.local'):
            return None

        # 构造 mDNS 查询报文
        parts = name.split('.')
        query = b'\x00\x00'  # Transaction ID
        query += b'\x00\x00'  # Flags (standard query)
        query += b'\x00\x01'  # Questions: 1
        query += b'\x00\x00\x00\x00\x00\x00'  # Answer/Auth/Additional: 0
        for p in parts:
            query += bytes([len(p)]) + p.encode('ascii')
        query += b'\x00'      # end of name
        query += b'\x00\x01'  # Type A
        query += b'\x00\x01'  # Class IN

        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind(('', 0))
            sock.setblocking(False)
            sock.sendto(query, ('224.0.0.251', 5353))

            deadline = time.time() + timeout
            while time.time() < deadline:
                ready = select.select([sock], [], [], 0.1)
                if ready[0]:
                    data, _ = sock.recvfrom(1024)
                    # 简单解析：跳过 header(12B) + question section，找 A record (type=1, class=1)
                    if len(data) > 12:
                        # 检查 Answer Count > 0
                        ancount = (data[6] << 8) | data[7]
                        if ancount > 0:
                            # 跳过 question section
                            idx = 12
                            # 跳过 QNAME
                            while idx < len(data) and data[idx] != 0:
                                idx += data[idx] + 1
                            idx += 1 + 4  # null terminator + QTYPE(2) + QCLASS(2)
                            # 解析 answer records
                            for _ in range(ancount):
                                if idx + 12 > len(data):
                                    break
                                # 跳过 NAME (可能是指针 0xC0xx 或内联)
                                if data[idx] & 0xC0 == 0xC0:
                                    idx += 2
                                else:
                                    while idx < len(data) and data[idx] != 0:
                                        idx += data[idx] + 1
                                    idx += 1
                                if idx + 10 > len(data):
                                    break
                                rtype = (data[idx] << 8) | data[idx+1]
                                rdlen = (data[idx+8] << 8) | data[idx+9]
                                idx += 10
                                if rtype == 1 and rdlen == 4 and idx + 4 <= len(data):
                                    ip = f"{data[idx]}.{data[idx+1]}.{data[idx+2]}.{data[idx+3]}"
                                    return ip
                                idx += rdlen
        except Exception as e:
            print(f"[mDNS] 查询异常: {e}")
        finally:
            sock.close()
        return None

    def _do_connect(self):
        """发起WebSocket连接"""
        addr = self.addr_var.get().strip()
        if not addr:
            self.conn_status_var.set("Enter address")
            return

        self.conn_status_var.set("Connecting…")
        self.conn_status_label.config(fg='#CC8800')
        self.conn_btn.config(state='disabled')
        self.addr_entry.config(state='disabled')

        # 在后台线程解析 .local 地址，避免阻塞 GUI
        def resolve_and_connect():
            resolved = addr
            if addr.endswith('.local'):
                self.gui_queue.put(lambda: self.conn_status_var.set("Resolving mDNS…"))
                # 先尝试系统 DNS 解析
                try:
                    ip = socket.getaddrinfo(addr, 80, socket.AF_INET, socket.SOCK_STREAM, 0, 0)
                    if ip:
                        resolved = ip[0][4][0]
                        print(f"[DNS] {addr} -> {resolved}")
                except socket.gaierror:
                    pass

                # 系统解析失败，手动 mDNS 查询
                if resolved == addr:
                    ip = self._resolve_mdns(addr, timeout=3.0)
                    if ip:
                        resolved = ip
                        print(f"[mDNS] {addr} -> {resolved}")
                    else:
                        self.gui_queue.put(lambda: self._on_connect_failed("mDNS failed"))
                        return

            url = f"ws://{resolved}:80/"
            asyncio.run_coroutine_threadsafe(self._async_connect(url), self.loop)

        threading.Thread(target=resolve_and_connect, daemon=True).start()

    async def _async_connect(self, url):
        """异步连接到ESP32 WebSocket服务器"""
        try:
            ws = await asyncio.wait_for(
                connect(url, max_size=1024 * 1024, ping_interval=5, ping_timeout=3,
                        close_timeout=2),
                timeout=5.0
            )
        except asyncio.TimeoutError:
            self.gui_queue.put((self._on_connect_failed, ("Timeout",), {}))
            return
        except Exception as e:
            reason = str(e)[:24] or type(e).__name__
            self.gui_queue.put((self._on_connect_failed, (reason,), {}))
            return

        with self.lock:
            self.ws = ws
            self.connected = True
        self._disconnect_reason = ""
        self.gui_queue.put(self._on_connected)
        try:
            # 接收循环是唯一读取者，握手在独立任务中等待相同事务号的 ACK。
            self._request_mode(ws, self.mode)
            async for message in ws:
                if self._closing:
                    break
                await self._handle_msg(message)
        except Exception as e:
            if not self._closing and not self._disconnect_reason:
                self._disconnect_reason = str(e)[:24] or type(e).__name__
        finally:
            self._mode_seq = None
            if self._mode_task is not None:
                self._mode_task.cancel()
                await asyncio.gather(self._mode_task, return_exceptions=True)
                self._mode_task = None
            self._pending_seq = None
            with self.lock:
                self.connected = False
                self.ws = None
            self.gui_queue.put((self._on_disconnected, (self._disconnect_reason,), {}))
            await self._async_disconnect(ws)

    def _on_connected(self):
        """连接成功的GUI更新"""
        self.conn_status_var.set("Waiting for ACK")
        self.conn_status_label.config(fg='#008800')
        self.conn_btn.config(text='■', state='normal')
        self.refresh_btn.config(state='disabled')
        self.status_canvas.itemconfig(self.status_light, fill='#00ff00')

    def _on_connect_failed(self, reason):
        """连接失败的GUI更新"""
        self.control_var.set(False)
        self.conn_status_var.set(reason)
        self.conn_status_label.config(fg='#CC0000')
        self.conn_btn.config(text='▶', state='normal')
        self.refresh_btn.config(state='disabled')
        self.addr_entry.config(state='normal')
        self.status_canvas.itemconfig(self.status_light, fill='#666666')

    def _on_disconnected(self, reason=""):
        """断开连接后的GUI更新和清理"""
        self.stop_capture()
        self.control_var.set(False)

        self.conn_status_var.set(reason or "Disconnected")
        self.conn_status_label.config(fg='#CC0000' if reason else '#555555')
        self.conn_btn.config(text='▶', state='normal')
        self.refresh_btn.config(state='disabled')
        self.addr_entry.config(state='normal')
        self.status_canvas.itemconfig(self.status_light, fill='#666666')
        self.bat_var.set("")
        self.device_battery = -1
        self.device_charging = False

    def _do_disconnect(self):
        """主动断开连接"""
        self.stop_capture()
        with self.lock:
            ws = self.ws
        if ws and self.loop:
            asyncio.run_coroutine_threadsafe(self._async_disconnect(ws), self.loop)

    async def _async_disconnect(self, ws):
        """异步关闭WebSocket"""
        try:
            await ws.close()
        except:
            pass

    # ---- 全刷 ----

    def _on_refresh_btn(self):
        """全刷按钮回调：截取当前画面，携带 full_refresh 标志发送"""
        if not self.connected or not self.is_capturing:
            return
        with self.lock:
            ws = self.ws
        if not ws or not self.loop:
            return

        self.refresh_btn.config(state='disabled')
        asyncio.run_coroutine_threadsafe(self._async_send_full_refresh(ws), self.loop)

    async def _async_send_full_refresh(self, ws):
        """异步截屏并发送一帧 full_refresh 数据"""
        loop = asyncio.get_running_loop()
        try:
            # 在线程中截屏+量化
            def _capture_and_encode():
                region = self.region()
                if not region:
                    return None, None
                img = self.proc.capture(region)
                if img is None:
                    return None, None
                with self.capture_lock:
                    mode = self.mode
                q = self.proc.quantize(img, mode)
                if q is None:
                    return None, None
                diff_base, diff_data = self.proc.forced_diff(q, mode)
                return q, (diff_base, diff_data, mode)

            cur_frame, result = await loop.run_in_executor(None, _capture_and_encode)
            if result is None:
                print("[全刷] 截屏失败")
                self.gui_queue.put(lambda: self.refresh_btn.config(state='normal'))
                return

            diff_base, diff_data, mode = result
            async with self._frame_tx:
                if self.is_capturing and self.mode == mode and self.ws is ws:
                    await self._send_frame(ws, cur_frame, diff_base, diff_data, full=True)

        except Exception as e:
            print(f"[全刷] 异常: {e}")
        finally:
            self.gui_queue.put(lambda: self.refresh_btn.config(
                state='normal' if self.connected else 'disabled'))

    # ---- 事务号与命令字 ----

    async def _send_frame(self, ws, frame, base, data, *, full=False):
        """由 _frame_tx 串行调用，避免全刷和普通帧共用同一待确认事务。"""
        seq = self._next_seq()
        mode_seq = self._mode_seq
        if not full:
            self._frame_send_count += 1
        status = full or self._frame_send_count % 100 == 0
        payload = self._build_cmd_header(seq, base, full_refresh=full, status_req=status) + data
        self._async_ack_event.clear()
        self._pending_seq = seq
        try:
            await ws.send(payload)
            if not full:
                self._record_frame_send()
            await asyncio.wait_for(self._async_ack_event.wait(), timeout=3.0 if full else 1.0)
        except asyncio.TimeoutError:
            self._force_keyframe = True
            return
        finally:
            self._pending_seq = None
        if self.ws is ws and self.is_capturing and self._mode_seq == mode_seq:
            self.proc.update_last_frame(frame)
            self._force_keyframe = False

    def _next_seq(self):
        with self._seq_lock:
            seq = self._seq_counter
            self._seq_counter = (self._seq_counter + 1) & 0xFFFF
            return seq

    def _build_cmd_header(self, seq, diff_base, full_refresh=False, status_req=False):
        flags = (diff_base & 0x03) | ((1 if full_refresh else 0) << 2) | ((1 if status_req else 0) << 3)
        return struct.pack('<HBB', seq, flags, 0)

    # ---- 模式切换 ----

    def _on_mode_changed(self):
        """模式选择回调"""
        new_mode = self.mode_var.get()
        self.stop_capture()
        with self.capture_lock:
            self.mode = new_mode

        with self.lock:
            ws = self.ws
        if ws and self.loop and self.connected:
            self.loop.call_soon_threadsafe(self._request_mode, ws, new_mode)
        print(f"[模式] 切换为: {new_mode}")

    def _request_mode(self, ws, mode):
        if ws is not self.ws:
            return
        if self._mode_task is not None:
            self._mode_task.cancel()
        self._mode_seq = self._next_seq()
        self._mode_ack = asyncio.Event()
        self._mode_task = asyncio.create_task(
            self._async_send_mode_and_start(ws, mode, self._mode_seq, self._mode_ack))

    async def _async_send_mode_and_start(self, ws, mode, seq, ack):
        """异步发送mode消息(带事务号)，等待ACK后启动捕获"""
        msg = json.dumps({
            "type": "mode",
            "mode": mode,
            "seq": seq,
            "disableDoubleClick": True,
            "disableLongPress": True,
        })

        try:
            await ws.send(msg)
            await asyncio.wait_for(ack.wait(), timeout=MODE_TIMEOUT)
        except asyncio.TimeoutError:
            self._disconnect_reason = "Mode ACK timeout"
        except Exception as e:
            self._disconnect_reason = str(e)[:24] or "Mode send failed"
        else:
            self.gui_queue.put((self._mode_ready, (ws, mode, seq), {}))
            return
        await self._async_disconnect(ws)

    def _mode_ready(self, ws, mode, seq):
        if self.ws is ws and self._mode_seq == seq and self.mode == mode:
            self.conn_status_var.set("Connected")
            self.refresh_btn.config(state='normal')
            self.start_capture(mode)

    # ---- 消息处理 ----

    async def _handle_msg(self, msg):
        try:
            data = json.loads(msg)
            msg_type = data.get('type')

            if msg_type == 'ack':
                ack_seq = data.get('seq', -1)
                if 'bat' in data:
                    self.device_battery = data['bat']
                    self.device_charging = data.get('chg', 0) == 1
                    chg_str = "⚡" if self.device_charging else ""
                    self.bat_var.set(f"🔋{self.device_battery}%{chg_str}")

                if self._pending_seq is not None and ack_seq == self._pending_seq:
                    self._pending_seq = None
                    self._async_ack_event.set()
                elif self._mode_seq is not None and ack_seq == self._mode_seq:
                    self._mode_ack.set()

            elif not self.is_capturing:
                return
            elif msg_type == 'click':
                x = max(0, min(data.get('x', 0), self.target_w - 1))
                y = max(0, min(data.get('y', 0), self.target_h - 1))
                region = self.region()
                if region:
                    x, y = self.proc.scale_coords(x, y, region)
                    self.gui_queue.put((self._perform_click, (x, y), {}))

            elif msg_type == 'swipe':
                startX = max(0, min(data.get('startX', 0), self.target_w - 1))
                startY = max(0, min(data.get('startY', 0), self.target_h - 1))
                endX = max(0, min(data.get('endX', 0), self.target_w - 1))
                endY = max(0, min(data.get('endY', 0), self.target_h - 1))
                duration = data.get('duration', 0)
                region = self.region()
                if region:
                    sx, sy = self.proc.scale_coords(startX, startY, region)
                    ex, ey = self.proc.scale_coords(endX, endY, region)
                    dx = ex - sx
                    dy = ey - sy
                    # duration 可用于计算滑动速度(像素/毫秒)，未来支持惯性滚动
                    self.gui_queue.put((self._perform_scroll, (-dx, dy), {}))

            elif msg_type == 'double_click':
                # 服务端转发的双击事件（disableDoubleClick=True 时触发）
                # 执行全刷，与按下 ⟳ 按钮等效
                print("[事件] 收到 double_click，执行全刷")
                self.gui_queue.put(self._on_refresh_btn)

            elif msg_type == 'long_press':
                # 服务端转发的长按事件（disableLongPress=True 时触发）
                # 执行断开连接，与原服务端行为等效
                print("[事件] 收到 long_press，断开连接")
                self.gui_queue.put(self._do_disconnect)

            elif msg_type == 'pinch':
                # 双指缩放事件：调整截图框大小
                direction = data.get('direction', '')
                center_x = data.get('x')
                center_y = data.get('y')
                if isinstance(center_x, (int, float)):
                    center_x = max(0, min(int(center_x), self.target_w - 1))
                else:
                    center_x = None
                if isinstance(center_y, (int, float)):
                    center_y = max(0, min(int(center_y), self.target_h - 1))
                else:
                    center_y = None
                print(f"[事件] 收到 pinch direction={direction}, center=({center_x},{center_y})")
                self.gui_queue.put(lambda d=direction, x=center_x, y=center_y: self._handle_pinch(d, x, y))

            else:
                print(f"[警告] 未知消息: {msg_type}")
        except Exception as e:
            print(f"[错误] 消息处理失败: {e}")

    def _perform_click(self, x, y):
        if not (self.connected and self.is_capturing and self.control_var.get()):
            return
        try:
            self.mouse.position = (x, y)
            self.mouse.click(Button.left, 1)
        except Exception as e:
            print(f"[错误] 点击失败: {e}")

    def _perform_scroll(self, dx, dy):
        if not (self.connected and self.is_capturing and self.control_var.get()):
            return
        try:
            self.mouse.scroll(dx, dy)
        except Exception as e:
            print(f"[错误] 滚动失败: {e}")

    def _client_point_to_region_offset(self, x_client, y_client, region_w, region_h):
        if region_w <= 0 or region_h <= 0:
            return 0.0, 0.0

        if region_w / region_h > 1:
            local_x = y_client * region_w / self.target_h
            local_y = (self.target_w - 1 - x_client) * region_h / self.target_w
            return local_x, local_y

        local_x = x_client * region_w / self.target_w
        local_y = y_client * region_h / self.target_h
        return local_x, local_y

    def _handle_pinch(self, direction, center_x=None, center_y=None):
        """处理双指缩放事件：调整截图框（canvas）大小
        out（张开）= 放大内容 = 截图框变小；in（捏合）= 缩小内容 = 截图框变大"""
        step = 5
        if direction == 'out':
            new_scale = max(self.scale - step, 30)   # 截图框缩小，内容放大
        else:
            new_scale = min(self.scale + step, 100)  # 截图框放大，内容缩小

        if new_scale == self.scale:
            return

        old_region = self.region()
        new_root_x = self.root.winfo_x()
        new_root_y = self.root.winfo_y()
        new_region_w = self.w * new_scale
        new_region_h = self.h * new_scale

        if center_x is not None and center_y is not None and old_region:
            anchor_x, anchor_y = self._client_point_to_region_offset(
                center_x, center_y, old_region[2] - old_region[0], old_region[3] - old_region[1])
            anchor_x += old_region[0]
            anchor_y += old_region[1]
            new_local_x, new_local_y = self._client_point_to_region_offset(
                center_x, center_y, new_region_w, new_region_h)
            new_root_x = round(anchor_x - self.pad - self.border - new_local_x)
            new_root_y = round(anchor_y - self.pad - self.border - new_local_y)

        self.scale = new_scale
        self.canvas_w = self.w * self.scale + 2 * self.border
        self.canvas_h = self.h * self.scale + 2 * self.border

        new_w = self.canvas_w + 2 * self.pad
        new_h = self.canvas_h + 2 * self.pad + 72
        self.root.geometry(f"{new_w}x{new_h}+{new_root_x}+{new_root_y}")

        # 区域变化，强制下一帧关键帧
        self._force_keyframe = True
        print(f"[缩放] scale={self.scale}, center=({center_x},{center_y}), 窗口={new_w}x{new_h}")

    # ---- 截屏区域 ----

    def region(self):
        if self._closing:
            return self.last_valid_region

        try:
            if self.root.state() == 'iconic':
                return self.last_valid_region
            if self.root.state() != 'normal':
                return None

            x, y = self.canvas.winfo_rootx(), self.canvas.winfo_rooty()
            w, h = self.canvas.winfo_width(), self.canvas.winfo_height()

            if w <= 2 * self.border or h <= 2 * self.border:
                return self.last_valid_region

            region = (x + self.border, y + self.border, x + w - self.border, y + h - self.border)
            x0, y0, x1, y1 = region

            if x1 <= x0 or y1 <= y0:
                return self.last_valid_region

            self.last_valid_region = region
            return region
        except:
            return self.last_valid_region

    # ---- 截屏+编码+发送 ----

    def _quick_change_count(self, cur, last):
        with self.proc.last_lock:
            last_view = last.T[::-1]
            last_flat = np.frombuffer(last_view.tobytes(), np.uint8)

        cur_flat = np.frombuffer(cur.T[::-1].tobytes(), np.uint8)
        cur_padded = np.pad(cur_flat, (0, self.proc._pad_len))
        last_padded = np.pad(last_flat, (0, self.proc._pad_len))
        cur_g = cur_padded.reshape(-1, 4)
        last_g = last_padded.reshape(-1, 4)

        return (~np.all(cur_g == last_g, 1)).sum()

    def _monitor_loop(self):
        """持久监控线程：截屏+量化+变化检测"""
        print("[Monitor] 线程启动")
        while not self._closing:
            with self.capture_lock:
                if not self.is_capturing:
                    break
                mode = self.mode

            region = self.region()
            if not region:
                time.sleep(self.monitor_interval)
                continue

            img = self.proc.capture(region)
            if img is None:
                time.sleep(self.monitor_interval)
                continue

            q = self.proc.quantize(img, mode)
            if q is None:
                time.sleep(self.monitor_interval)
                continue

            cnt = self._quick_change_count(q, self.proc.last)

            if cnt >= self.proc.thresh:
                with self._frame_lock:
                    self._pending_frame = q
                if self.loop and self._async_sender_trigger:
                    self.loop.call_soon_threadsafe(self._async_sender_trigger.set)

            time.sleep(self.monitor_interval)

        print("[Monitor] 线程退出")

    async def _sender_loop(self, session_seq):
        """异步 sender 协程"""
        print("[Sender] 协程启动")
        loop = asyncio.get_event_loop()

        while not self._closing:
            await self._async_sender_trigger.wait()
            self._async_sender_trigger.clear()

            if self._closing or not self.is_capturing or self._mode_seq != session_seq:
                break

            with self._frame_lock:
                cur_frame = self._pending_frame
                self._pending_frame = None
            if cur_frame is None:
                continue

            with self.capture_lock:
                mode = self.mode

            ws, mode_seq = self.ws, self._mode_seq
            async with self._frame_tx:
                if not ws or ws is not self.ws or mode_seq != self._mode_seq or not self.is_capturing:
                    break
                encoder = self.proc.forced_diff if self._force_keyframe else self.proc.best_diff
                encoded = await loop.run_in_executor(None, encoder, cur_frame, mode)
                if self.ws is not ws or not self.is_capturing or mode_seq != self._mode_seq:
                    break
                try:
                    await self._send_frame(ws, cur_frame, *encoded[:2])
                except Exception:
                    await self._async_disconnect(ws)
                    break

        print("[Sender] 协程退出")

    def _record_frame_send(self):
        current_time = time.time()
        self.fps_timestamps.append(current_time)
        cutoff_time = current_time - 3.0
        self.fps_timestamps = [t for t in self.fps_timestamps if t > cutoff_time]

        fps = len(self.fps_timestamps) / 3.0 if len(self.fps_timestamps) > 1 else 0
        self.fps_var.set(f"FPS: {fps:.1f}")

    def start_capture(self, mode=None):
        if self._closing:
            return

        with self.capture_lock:
            if self.is_capturing:
                return

            if mode is not None and mode in [0, 1]:
                self.mode = mode
            self.is_capturing = True
            self.proc.reset_last_to_white()
            self._pending_frame = None
            self._force_keyframe = True
            self._frame_send_count = 0
            self.fps_timestamps.clear()

        print(f"[捕获] 启动，模式={self.mode}")

        if self.loop and self._async_sender_trigger:
            asyncio.run_coroutine_threadsafe(self._sender_loop(self._mode_seq), self.loop)

        if not self._closing:
            if self._monitor_thread is None or not self._monitor_thread.is_alive():
                self._monitor_thread = threading.Thread(target=self._monitor_loop, daemon=True)
                self._monitor_thread.start()

    def stop_capture(self):
        if self._closing:
            return

        with self.capture_lock:
            if not self.is_capturing:
                return

            self.is_capturing = False
            self.proc.reset_last_to_white()
            self._force_keyframe = True
            self.fps_timestamps.clear()
            self.fps_var.set("FPS: 0")
            if self.loop and self._async_sender_trigger:
                self.loop.call_soon_threadsafe(self._async_sender_trigger.set)

        print("[捕获] 停止")

    # ---- 关闭 ----

    def close(self):
        if self._closing:
            os._exit(0)

        print("\n" + "=" * 50)
        print("[关闭] 正在停止所有组件...")

        self._closing = True

        if self.loop and self._async_sender_trigger:
            self.loop.call_soon_threadsafe(self._async_sender_trigger.set)
        self.stop_capture()
        self.running = False

        with self.lock:
            ws = self.ws
        if ws and self.loop:
            try:
                future = asyncio.run_coroutine_threadsafe(ws.close(), self.loop)
                future.result(timeout=1.0)
            except:
                pass
            self.ws = None
            self.connected = False

        if self.loop:
            self.loop.call_soon_threadsafe(self.loop.stop)

        time.sleep(0.2)
        try:
            self.root.destroy()
        except:
            pass

        print("[关闭] 程序已完全退出")
        print("=" * 50 + "\n")
        os._exit(0)


if __name__ == '__main__':
    for stream in (sys.stdout, sys.stderr):
        if stream is not None and not stream.isatty():
            stream.reconfigure(encoding="utf-8")
    if sys.argv[1:] == ["--self-test"]:
        # 验证打包后的 Tcl、图像编码和模块导入，不连接设备或读取桌面。
        if not tk.Tcl().eval("info patchlevel"):
            raise RuntimeError("Tcl initialization failed")
        processor = ScreenProcessor(8, 8)
        frame = processor.quantize(np.full((8, 8, 3), 255, np.uint8), 0)
        if processor.diff(frame) != (bytes(2), 0):
            raise RuntimeError("Frame encoding failed")
        raise SystemExit(0)
    print("=" * 50)
    print(f"EDCBook Caster {VERSION} — 投屏客户端")
    print("请输入设备地址后点击连接")
    print("=" * 50 + "\n")

    app = App()
    app.root.mainloop()
