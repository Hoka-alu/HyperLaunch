package com.hyperlaunch.app

import android.os.Process
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

class ShellUserService : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    override fun readFile(path: String): String {
        return try {
            File(path).readText().trim()
        } catch (t: Throwable) {
            "ERR: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    override fun runCommand(command: String): String {
        return try {
            val pb = ProcessBuilder("sh", "-c", command)
            pb.redirectErrorStream(true)
            val proc = pb.start()
            val out = StringBuilder()
            val reader = proc.inputStream.bufferedReader()

            val readerThread = Thread {
                try {
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (out.length < 32768) {
                            out.appendLine(line)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            readerThread.start()

            val finished = proc.waitFor(12, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                readerThread.join(500)
                "TIMEOUT (12s):\n${out.toString().trim()}"
            } else {
                readerThread.join(1000)
                val code = proc.exitValue()
                val body = out.toString().trim()
                if (code == 0) body else "[exit=$code]\n$body"
            }
        } catch (t: Throwable) {
            "ERR: ${t.javaClass.simpleName}: ${t.message}"
        }
    }
}
