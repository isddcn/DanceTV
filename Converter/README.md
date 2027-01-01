# DanceTV Converter · IPK → DTV

[Windows x64 download](https://github.com/isddcn/DanceTV/releases/tag/converter-v1.0.0) · [简体中文](#使用方法)

Convert compatible local Switch 2022 (NX) and PC v5 IPK song packages for DanceTV. Use only files you have permission to convert. No network connection, account or song catalog is required. No songs are supplied.

1. Download the Windows executable. Obtain [FFmpeg](https://ffmpeg.org/download.html) with libx264 separately. Select ffmpeg.exe in the app or put it next to the converter.
2. Select one or more IPKs. **Inspect** lists recognized maps without writing files. Leave Version empty to use the numeric filename prefix, numeric parent folder or OriginalJDVersion, in that order. Supply a numeric override if necessary.
3. Select a library root, e.g. DTV. Choose Source to keep the video dimensions or set a height limit. **Convert** writes one DTV per song under DTV/songs/. Existing outputs are never replaced.
4. In DanceTV, select the library root and refresh the song list. Embedded artwork is retained for the player to extract.

The converter reads standard maps with one WebM coach video, main OGG and music timeline per song. It encodes the video as H.264/MP4 while retaining the internal video path for player compatibility. Audio, timelines, original motion data and existing camera references are copied without re-encoding. It does not generate pose data. The optional _c suffix indicates gesture or embedded pose data, not a guarantee of camera tracking quality. Allow space for temporary media and the output. Incomplete, encrypted or non-song packages are unsupported.

## 使用方法

适用于 Switch 2022（NX）和 PC 的兼容 v5 IPK 歌曲包。工具离线运行，只输出 DTV。请仅转换有权使用的文件。

1. 下载 Windows 64 位工具，另备支持 libx264 的 [FFmpeg](https://ffmpeg.org/download.html)。将 ffmpeg.exe 与工具放在同一目录，或在界面中选择它。
2. 可多选 IPK。点「检查」只读识别歌曲。版本号留空时，依次读取文件名前缀、上级数字目录、包内 OriginalJDVersion。识别不到时手动填数字。
3. 选择曲库根目录，例如 DTV。默认保留视频尺寸，也可限制高度。点「开始转换」，每首歌单独生成到 DTV/songs/，已有同名文件会跳过并报错。
4. 游戏里选择 DTV 根目录，刷新歌曲列表。原包内的封面保留，由播放器提取。

每首歌曲需要一条 WebM 教练视频、主 OGG 和音乐时间轴。仅将视频转为 H.264/MP4，保留原视频条目路径，音轨、时间轴、原始动作和已有摄像头参考数据原样保留。不会生成新动作。文件名中的 _c 表示检测到手势或姿态数据。请预留临时文件空间。不支持加密包、缺失资源的包和非歌曲包。

## Python 3.10+ · CLI

Run from this directory. The GUI requires Tk. For the command line, put FFmpeg on PATH or use --ffmpeg. Omitting -o inspects the file without writing.

    python converter.py
    python converter.py song.ipk
    python converter.py song.ipk -o DTV
    python converter.py collection.ipk -o DTV --map example --height 720 --version 2022

Build a Windows GUI with PyInstaller and keep FFmpeg separate.

    python -m pip install pyinstaller
    python -m PyInstaller --onefile --windowed --exclude-module imageio_ffmpeg converter.py
