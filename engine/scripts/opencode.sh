#!/system/bin/sh
exec "$AC_LDMUSL" --library-path "$AC_LIBPATH" "$AC_OPENCODE_BIN" "$@" 9<"$AC_RESOLV"
