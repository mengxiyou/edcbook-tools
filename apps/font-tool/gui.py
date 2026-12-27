"""EDB-BIN 桌面前端。所有 Tk 调用留在主线程。"""
from pathlib import Path
import queue
import threading
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

from edb_bin import CHARSETS, VERSION, Cancelled, generate


class FontTool:
    def __init__(self, root):
        self.root = root
        self.en = False
        self.running = False
        self.stop = threading.Event()
        self.events = queue.Queue()
        self.source = tk.StringVar()
        self.output = tk.StringVar()
        self.base = tk.StringVar()
        self.charset = "common"
        self.custom = tk.StringVar()
        self.size = tk.StringVar(value="30")
        self.format = tk.StringVar(value="V2")
        self.white = tk.StringVar(value="32")
        self.black = tk.StringVar(value="223")
        self.last_auto = ""
        self.size.trace_add("write", self.suggest_output)
        self.source.trace_add("write", self.suggest_output)
        self.panel = ttk.Frame(root, padding=(24, 18))
        self.panel.grid(sticky="nsew")
        root.columnconfigure(0, weight=1)
        root.rowconfigure(0, weight=1)
        root.protocol("WM_DELETE_WINDOW", self.close)
        self.layout()
        root.minsize(root.winfo_reqwidth(), root.winfo_reqheight())

    def t(self, zh, en):
        return en if self.en else zh

    def layout(self):
        for child in self.panel.winfo_children():
            child.destroy()
        t = self.t
        self.root.title(f"EDCBook · {t('字体工具', 'Font Tool')} {VERSION}")
        panel = self.panel
        panel.columnconfigure(1, weight=1)
        head = ttk.Frame(panel)
        head.grid(row=0, column=0, columnspan=3, sticky="ew", pady=(0, 16))
        ttk.Label(head, text="EDB-BIN", font=("Segoe UI", 18, "bold")).pack(side="left")
        ttk.Label(head, text=f"   EDCBook   /   {VERSION}", foreground="#677384").pack(side="left")
        self.language = ttk.Button(head, text=t("English", "简体中文"), command=self.switch, width=9)
        self.language.pack(side="right")

        def row(index, label, variable, action):
            ttk.Label(panel, text=label).grid(row=index, column=0, sticky="w", padx=(0, 16))
            entry = ttk.Entry(panel, textvariable=variable, width=46)
            entry.grid(row=index, column=1, sticky="ew", pady=5)
            button = ttk.Button(panel, text=t("浏览", "Browse"), command=action, width=9)
            button.grid(row=index, column=2, padx=(8, 0))
            return entry, button

        row(1, t("源字体", "Source"), self.source, self.pick_source)
        row(2, t("输出文件", "Output"), self.output, self.pick_output)
        ttk.Separator(panel).grid(row=3, columnspan=3, sticky="ew", pady=12)
        ttk.Label(panel, text=t("格式", "Format")).grid(row=4, column=0, sticky="w")
        formats = ttk.Frame(panel)
        formats.grid(row=4, column=1, columnspan=2, sticky="w")
        for value, desc in (("V2", t("紧凑索引", "Compact")), ("V1", t("兼容旧固件", "Legacy firmware"))):
            ttk.Radiobutton(formats, text=f"{value}  {desc}", variable=self.format,
                            value=value).pack(side="left", padx=(0, 18))
        ttk.Label(panel, text=t("生成参数", "Settings")).grid(row=5, column=0, sticky="w")
        params = ttk.Frame(panel)
        params.grid(row=5, column=1, columnspan=2, sticky="w", pady=12)
        for label, var, low, high in ((t("字号 px", "Size px"), self.size, 24, 64),
                                      (t("白色门限", "White"), self.white, 16, 92),
                                      (t("黑色门限", "Black"), self.black, 159, 239)):
            ttk.Label(params, text=label).pack(side="left", padx=(0, 5))
            ttk.Spinbox(params, textvariable=var, from_=low, to=high, width=5).pack(side="left", padx=(0, 14))
        ttk.Label(panel, text=t("字符集", "Characters")).grid(row=6, column=0, sticky="w")
        choices = [t("常用中文和西文", "Common Chinese and Latin"),
                   t("字体全部 BMP 字符", "All BMP characters"),
                   t("仅自定义范围", "Custom ranges only"),
                   t("内置字库范围（去韩文）", "Device preset without Korean"),
                   t("完整 GBK 和 ASCII", "Complete GBK and printable ASCII"),
                   t("继承 V1 字符表（去韩文）", "Inherit V1 without Korean")]
        self.chooser = ttk.Combobox(panel, values=choices, state="readonly")
        self.chooser.grid(row=6, column=1, columnspan=2, sticky="ew")
        self.chooser.current((CHARSETS + ("inherit",)).index(self.charset))
        self.chooser.bind("<<ComboboxSelected>>", self.configure_charset)
        ttk.Label(panel, text=t("自定义范围", "Ranges")).grid(row=7, column=0, sticky="w")
        self.extra = ttk.Entry(panel, textvariable=self.custom)
        self.extra.grid(row=7, column=1, columnspan=2, sticky="ew", pady=(10, 2))
        ttk.Label(panel, text="0x0020-0x007E, U+4E00", foreground="#677384").grid(row=8, column=1, sticky="w")
        self.old = row(9, t("V1 文件", "V1 source"), self.base, self.pick_base)
        self.configure_charset()
        ttk.Separator(panel).grid(row=10, columnspan=3, sticky="ew", pady=12)
        self.progress = ttk.Progressbar(panel)
        self.progress.grid(row=11, columnspan=3, sticky="ew")
        self.status = ttk.Label(panel, text=t("字号 24–64 px，HD 设备请用 30–64 px",
                                               "Size 24–64 px. Use 30–64 px for HD."))
        self.status.grid(row=12, columnspan=3, sticky="w", pady=8)
        buttons = ttk.Frame(panel)
        buttons.grid(row=13, columnspan=3, sticky="ew")
        ttk.Label(buttons, text=t("梦西游啊游", "Mengxiyou"), foreground="#677384").pack(side="left")
        self.start = ttk.Button(buttons, text=t("生成字体", "Generate"), command=self.submit, width=16)
        self.start.pack(side="right")
        self.cancel = ttk.Button(buttons, text=t("取消", "Cancel"), command=self.stop.set, state="disabled")
        self.cancel.pack(side="right", padx=8)

    def switch(self):
        self.en = not self.en
        self.layout()

    def configure_charset(self, *_):
        self.charset = (CHARSETS + ("inherit",))[self.chooser.current()]
        self.extra.configure(state="normal" if self.charset in ("common", "custom") else "disabled")
        for widget in self.old:
            widget.configure(state="normal" if self.charset == "inherit" else "disabled")

    def suggest_output(self, *_):
        if self.source.get() and self.output.get() in ("", self.last_auto) and self.size.get().isdigit():
            src = Path(self.source.get())
            self.last_auto = str(src.parent / f"{src.stem}_{self.size.get()}.bin")
            self.output.set(self.last_auto)

    def pick_source(self):
        path = filedialog.askopenfilename(filetypes=[("TTF / OTF / TTC", "*.ttf *.otf *.ttc")])
        if path:
            self.source.set(path)

    def pick_output(self):
        path = filedialog.asksaveasfilename(defaultextension=".bin", initialfile=Path(self.output.get()).name,
                                            filetypes=[("EDB-BIN", "*.bin")], confirmoverwrite=False)
        if path:
            self.output.set(path)

    def pick_base(self):
        path = filedialog.askopenfilename(filetypes=[("EDB-BIN V1", "*.bin")])
        if path:
            self.base.set(path)

    def submit(self):
        if self.running:
            return
        t = self.t
        inherit = self.charset == "inherit"
        source, output = Path(self.source.get()), Path(self.output.get())
        if not source.is_file() or (inherit and not Path(self.base.get()).is_file()):
            messagebox.showerror("EDB-BIN", t("请选择有效的输入文件", "Choose valid input files."))
            return
        try:
            size, white, black = map(int, (self.size.get(), self.white.get(), self.black.get()))
        except ValueError:
            messagebox.showerror("EDB-BIN", t("字号和门限必须为整数", "Enter whole numbers for size and thresholds."))
            return
        force = output.is_file()
        if force and not messagebox.askyesno("EDB-BIN", t("覆盖已有文件？", "Replace existing file?") + f"\n{output}"):
            return
        options = dict(source_font=source, output=output, font_size=size, white=white, black=black,
                       version=int(self.format.get()[1]), force=force, cancel=self.stop,
                       charset="full" if inherit else self.charset,
                       base_v1=Path(self.base.get()) if inherit else None,
                       custom=self.custom.get() if self.charset in ("common", "custom") else "")
        self.running = True
        self.stop.clear()
        self.progress.configure(value=0)
        self.status.configure(text=t("正在读取字体…", "Reading font…"))
        for widget in self.start, self.language:
            widget.configure(state="disabled")
        self.cancel.configure(state="normal")
        threading.Thread(target=self.worker, args=(options,), daemon=True).start()
        self.root.after(50, self.poll)

    def worker(self, options):
        def progress(done, count):
            self.events.put(("progress", (done, count)))

        try:
            self.events.put(("done", generate(**options, progress=progress)))
        except Cancelled:
            self.events.put(("cancel", None))
        except Exception as error:
            self.events.put(("error", str(error)))

    def poll(self):
        t = self.t
        while True:
            try:
                kind, value = self.events.get_nowait()
            except queue.Empty:
                self.root.after(50, self.poll)
                return
            if kind == "progress":
                done, count = value
                self.progress.configure(maximum=count, value=done)
                self.status.configure(text=f"{done:,} / {count:,}    {done / count:.1%}")
                continue
            self.running = False
            self.cancel.configure(state="disabled")
            for widget in self.start, self.language:
                widget.configure(state="normal")
            if kind == "done":
                text = t(f"已生成 {value.count:,} 条，跳过 {value.missing:,} 个缺字",
                         f"{value.count:,} entries, {value.missing:,} missing")
                self.status.configure(text=f"{text}    {value.size / 1024:.1f} KiB")
                messagebox.showinfo("EDB-BIN", f"{text}\n{value.path}")
            else:
                self.progress.configure(value=0)
                self.status.configure(text=t("已取消", "Cancelled") if kind == "cancel" else t("生成失败", "Failed"))
                if kind == "error":
                    messagebox.showerror("EDB-BIN", value)
            return

    def close(self):
        if self.running:
            self.stop.set()
            self.root.after(100, self.close)
        else:
            self.root.destroy()


def run():
    root = tk.Tk()
    FontTool(root)
    root.mainloop()
