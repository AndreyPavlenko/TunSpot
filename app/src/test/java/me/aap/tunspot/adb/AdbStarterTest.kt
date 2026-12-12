package me.aap.tunspot.adb

import org.junit.Assert.assertTrue
import org.junit.Test

class AdbStarterTest {
    @Test
    fun standardPath() {
        val cmd = AdbStarter.buildStartServerCommand("/data/app/~~abc==/me.aap.tunspot-xyz==/base.apk")
        listOf(
            "CLASSPATH='/data/app/~~abc==/me.aap.tunspot-xyz==/base.apk'", "ShellServer --daemon",
            "/data/local/tmp/tunspot", "server.pid", "trap '' HUP", "OK:", "FAIL",
        ).forEach { assertTrue(it, it in cmd) }
    }

    @Test
    fun quoteEscaped() {
        val cmd = AdbStarter.buildStartServerCommand("/data/app/it's/base.apk")
        assertTrue(cmd, "CLASSPATH='/data/app/it'\\''s/base.apk'" in cmd)
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankPath() {
        AdbStarter.buildStartServerCommand(" ")
    }
}
