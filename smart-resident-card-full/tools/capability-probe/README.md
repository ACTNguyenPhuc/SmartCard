# Capability probe (Java Card 3.2 / Simulator v26.0)

Applet dò khả năng thuật toán + client; kết quả được tóm tắt trong `docs/KEY_MANAGEMENT.md` §3.
Chạy: `$env:PROBE_ONLY="env,aes,gcm,pss,oaep,hmac"; powershell -File tools\capability-probe\run-probe.ps1`
(đặt `PSS_FULL=true` để chạy PSS thủ công; `PSS_TESTS=19|20|21|24` chạy `Signature` PSS gốc — **sẽ làm sập jcsw.exe**, đó là kết quả cần ghi nhận).
