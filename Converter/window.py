"""Bilingual Windows front end for the offline converter."""
import queue
import threading
import tkinter as tk
from tkinter import filedialog, ttk


def launch(convert):
    app = tk.Tk()
    app.title("DanceTV   /   IPK → DTV   1.0")
    app.minsize(690, 480)
    form = ttk.Frame(app, padding=16)
    form.pack(fill="both", expand=True)
    form.columnconfigure(1, weight=1)
    form.rowconfigure(6, weight=1)
    paths = []
    root, version, ffmpeg = [tk.StringVar() for _ in range(3)]
    events = queue.Queue()
    busy = False

    def choose():
        files = filedialog.askopenfilenames(filetypes=[("IPK", "*.ipk")])
        if files:
            paths[:] = files
            summary.configure(text=f"{len(files)} IPK · {files[0].split('/')[-1]}")

    def browse(target):
        result = filedialog.askdirectory() if target is root else filedialog.askopenfilename(title="FFmpeg")
        if result:
            target.set(result)

    ttk.Button(form, text="Select IPKs / 选择歌曲包", command=choose).grid(row=0, column=0, sticky="ew")
    summary = ttk.Label(form, text="0 IPK", width=36)
    summary.grid(row=0, column=1, sticky="ew", padx=12)
    for i, (target, label) in enumerate([(root, "Library root / 曲库根目录"), (ffmpeg, "FFmpeg / 自动查找")], 1):
        ttk.Button(form, text=label, command=lambda t=target: browse(t)).grid(row=i, column=0, sticky="ew", pady=4)
        ttk.Entry(form, textvariable=target).grid(row=i, column=1, sticky="ew", padx=12)
    ttk.Label(form, text="Version / 版本号（可空）").grid(row=3, column=0)
    ttk.Entry(form, textvariable=version).grid(row=3, column=1, sticky="ew", padx=12)
    ttk.Label(form, text="Height limit / 高度上限").grid(row=4, column=0)
    limit = ttk.Combobox(form, values=["Source / 原始", "720", "1080"], state="readonly")
    limit.current(0)
    limit.grid(row=4, column=1, sticky="ew", padx=12)
    output = tk.Text(form, height=14, width=60, wrap="word", state="disabled", bg="#101829", fg="#b1f5df", padx=10, pady=10)
    output.grid(row=6, column=0, columnspan=2, sticky="nsew")

    def start(inspect):
        nonlocal busy
        if not paths or (not inspect and not root.get().strip()):
            events.put("Choose IPKs and library root / 请选择歌曲包和曲库根目录")
            return
        batch = paths.copy()
        args = (None if inspect else root.get().strip(), version.get().strip(),
                [None, 720, 1080][limit.current()], ffmpeg.get().strip())
        busy = True
        for button in buttons:
            button.configure(state="disabled")

        def work():
            errors = 0
            for file in batch:
                events.put(file)
                try:
                    errors += convert(file, *args, log=events.put)
                except Exception as exc:
                    events.put("ERROR · " + str(exc))
                    errors += 1
            events.put(f"Done / 已完成 · Errors / 错误 {errors}")
            events.put(None)
        threading.Thread(target=work).start()

    def poll():
        nonlocal busy
        while not events.empty():
            line = events.get()
            if line is None:
                busy = False
                for button in buttons:
                    button.configure(state="normal")
            else:
                output.configure(state="normal")
                output.insert("end", line + "\n")
                output.see("end")
                output.configure(state="disabled")
        app.after(120, poll)

    buttons = [ttk.Button(form, text="Inspect / 检查", command=lambda: start(True)),
               ttk.Button(form, text="Convert to songs/   ·   开始转换", command=lambda: start(False))]
    for i, button in enumerate(buttons):
        button.grid(row=5, column=i, sticky="ew", padx=i*12, pady=12)
    app.protocol("WM_DELETE_WINDOW", lambda: events.put("Please wait / 转换中，请稍候") if busy else app.destroy())
    poll()
    app.mainloop()
