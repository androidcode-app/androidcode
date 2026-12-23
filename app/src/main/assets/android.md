## Commands

Your shell tool runs in Android's own shell, `/system/bin/sh` with toybox, as the app's user. There is
no package manager, no sudo and no root there. Common tools like `ls`, `cat`, `grep`, `sed`, `find`,
`tar` and `unzip` usually exist; Python, Node, git and compilers do not. Check with `command -v` first.

When you need a real Linux userland (python, node, git, clang, ssh, ffmpeg...), use the `termux_run`
tool from the `androidcode` MCP server: it runs bash inside Termux, where `pkg install -y NAME`
installs anything. When you need system-level access on a rooted phone, use `root_run` (ask first, as described in "Root and ADB permission"). If root is not available or fails, `adb_run` can run shell commands through ADB when the person has connected the ADB service in AndroidCode.

Android blocks running programs from app folders and shared storage, so a script you write runs
through its interpreter (`sh script.sh`), not as `./script`.
