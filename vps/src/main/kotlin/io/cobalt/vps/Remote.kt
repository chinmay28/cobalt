package io.cobalt.vps

import java.io.IOException
import java.io.OutputStream

/** The scripts run on the VPS: server/internal/vps/remote, which the web app runs too. */
internal object Remote {
    // The shell reads the whole script before any of it runs, and gives what
    // it runs an empty input: a program that read its input would otherwise
    // eat the rest of the script.
    private const val TAKE_IN = "bash -c 'exec 2>&1; script=\"\$(cat)\"; exec </dev/null; eval \"\$script\"'"
    private val SAID = Regex("^([a-z][a-z-]*)=(.*)$")
    private val COLOURS = Regex("\u001b\\[[0-9;]*m")
    private const val LAST = 6

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun script(name: String): String =
        requireNotNull(Remote::class.java.getResourceAsStream("/$name.sh")) { "no script $name" }.use { it.readBytes().decodeToString() }

    /**
     * Has the machine run [name].sh with [vars] set, and returns the
     * name=value lines it said. Every other line goes to [heard]. [sudo] is
     * for a user who is not root. Throws an [IOException] with the last it
     * said when it does not come to a good end.
     */
    fun run(ssh: Ssh, name: String, sudo: Boolean, vars: Map<String, String> = emptyMap(), heard: (String) -> Unit = {}): Map<String, String> {
        val text = vars.entries.joinToString("") { (k, v) -> "$k=${quote(v)}\n" } + script(name)
        return hear(ssh, TAKE_IN, sudo, { it.write(text.toByteArray()) }, heard)
    }

    /** Has the machine unpack the .tar.gz that [write] writes, and returns the directory it is in. */
    fun send(ssh: Ssh, sudo: Boolean, write: (OutputStream) -> Unit): String =
        hear(ssh, "bash -c " + quote(script("receive")), sudo, write)["dir"] ?: throw IOException("The VPS did not say where it put what it was sent")

    private fun hear(ssh: Ssh, command: String, sudo: Boolean, input: (OutputStream) -> Unit, heard: (String) -> Unit = {}): Map<String, String> {
        val said = LinkedHashMap<String, String>()
        val last = ArrayDeque<String>()
        val ended = ssh.exec(if (sudo) "sudo -n $command" else command, input) { line ->
            val text = COLOURS.replace(line, "").trim()
            val pair = SAID.find(text)
            when {
                text.isEmpty() -> Unit
                pair != null -> said[pair.groupValues[1]] = pair.groupValues[2]
                else -> {
                    last += text
                    if (last.size > LAST) last.removeFirst()
                    heard(text)
                }
            }
        }
        if (ended != 0) throw IOException(last.joinToString("\n").ifEmpty { "It ended with $ended" })
        return said
    }

    /** Whether we are root there, or else whether sudo makes us so without a password: (root, sudo). */
    fun root(ssh: Ssh): Pair<Boolean, Boolean> {
        fun ask(command: String) = buildString { ssh.exec(command) { append(it.trim()) } }
        if (ask("id -u") == "0") return true to false
        return false to (ask("sudo -n id -u 2>/dev/null") == "0")
    }

    /** What is installed: the server's source, packed with the app. */
    fun pack(to: OutputStream) {
        requireNotNull(Remote::class.java.getResourceAsStream("/vps/server.tar.gz")) { "the server is not packed with this app" }.use { it.copyTo(to) }
    }
}
