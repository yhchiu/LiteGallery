#!/usr/bin/env bash
# Exercise the release gate without an emulator or Android SDK.
export ANDROID_SERIAL=test
source "$(dirname "$0")/05f-run.sh"
tmp=$(mktemp -d)
trap 'rm -f "$tmp/adb"; rmdir "$tmp"' EXIT
cat > "$tmp/adb" <<'END'
#!/usr/bin/env bash
printf '%b\r\n' "$OUTPUT"
exit "${STATUS:-0}"
END
chmod +x "$tmp/adb"
export PATH="$tmp:$PATH"
export OUTPUT='INSTRUMENTATION_STATUS_CODE: 0\r\nOK (1 test)'
run_case success
if STATUS=1 run_case transport; then exit 1; fi
for OUTPUT in 'OK (0 tests)' 'OK (1 test)' 'INSTRUMENTATION_STATUS_CODE: -3\nOK (1 test)' \
    'INSTRUMENTATION_STATUS_CODE: 0\nFAILURES!!!' \
    'INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_STATUS_CODE: -2\nOK (1 test)'; do
    if run_case invalid; then exit 1; fi
done
echo 'Rejected transport failure, incomplete, skipped and failed results'
