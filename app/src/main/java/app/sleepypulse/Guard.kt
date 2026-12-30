package app.sleepypulse

/** 用一个很小的 root 脚本看护小米运动健康，App 自身不需要常驻。 */
object Guard {
    private const val SCRIPT = "/data/adb/service.d/sleepypulse_guard.sh"
    private const val PID = "/data/adb/sleepypulse_guard.pid"
    const val WAKE = "am start-service -n com.mi.health/com.xiaomi.fitness.keep_alive.KeepAliveService; " +
        "am start-service -n com.mi.health/com.xiaomi.fitness.device.manager.internal.DeviceManagerService"

    private val body = """
        #!/system/bin/sh
        echo ${'$'}${'$'} > $PID
        until [ "${'$'}(getprop sys.boot_completed)" = 1 ]; do sleep 10; done
        for p in com.mi.health app.sleepypulse; do
          dumpsys deviceidle whitelist +${'$'}p
          cmd appops set ${'$'}p RUN_IN_BACKGROUND allow
          cmd appops set ${'$'}p RUN_ANY_IN_BACKGROUND allow
          cmd appops set ${'$'}p 10008 allow
        done >/dev/null 2>&1
        while [ -f $SCRIPT ]; do
          if ! pidof com.mi.health >/dev/null; then
            log -t SleepyPulse "guard: 拉起小米运动健康"
            { $WAKE; } >/dev/null 2>&1
          fi
          sleep 60
        done
    """.trimIndent()

    private val stop = "[ -f $PID ] && grep -q sleepypulse_guard /proc/\$(cat $PID)/cmdline 2>/dev/null && kill \$(cat $PID); rm -f $PID"

    fun su(commands: String): Pair<Boolean, String> = runCatching {
        val p = ProcessBuilder("su").redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write("$commands\nexit \$?\n") }
        val out = p.inputStream.bufferedReader().readText()
        (p.waitFor() == 0) to out
    }.getOrDefault(false to "")

    fun enable() = su(
        "$stop\nmkdir -p /data/adb/service.d\ncat > $SCRIPT <<'SPEOF'\n$body\nSPEOF\n" +
            "chmod 755 $SCRIPT && { setsid sh $SCRIPT </dev/null >/dev/null 2>&1 & }",
    ).first

    fun disable() = su("$stop\nrm -f $SCRIPT").first
}
