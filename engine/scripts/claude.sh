#!/system/bin/sh
exec "$AC_LDMUSL" --library-path "$AC_LIBPATH" "$AC_CLAUDE_BIN" "$@" 9<"$AC_RESOLV"
