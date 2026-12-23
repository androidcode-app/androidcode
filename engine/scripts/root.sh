#!/system/bin/sh
if [ "$1" = "-c" ]; then
    AC_ROOT_CMD="$2"
    AC_ROOT_CWD="$PWD"
    export AC_ROOT_CMD AC_ROOT_CWD
    exec "${AC_SU:-su}" --preserve-environment -c 'cd "$AC_ROOT_CWD" 2>/dev/null; eval "$AC_ROOT_CMD"'
fi
exec "${AC_SU:-su}" --preserve-environment "$@"
