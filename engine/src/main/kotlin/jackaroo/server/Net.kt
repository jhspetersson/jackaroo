package jackaroo.server

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** Minimal JSON writer/reader (maps, lists, strings, numbers, booleans, null). */
object Json {
    fun write(v: Any?): String = StringBuilder().also { w(it, v) }.toString()

    private fun w(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> str(sb, v)
            is Number, is Boolean -> sb.append(v.toString())
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, x) in v) { if (!first) sb.append(','); first = false; str(sb, k.toString()); sb.append(':'); w(sb, x) }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (x in v) { if (!first) sb.append(','); first = false; w(sb, x) }
                sb.append(']')
            }
            is IntArray -> w(sb, v.toList())
            is BooleanArray -> w(sb, v.toList())
            is Array<*> -> w(sb, v.toList())
            else -> str(sb, v.toString())
        }
    }

    private fun str(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        sb.append('"')
    }

    fun parse(s: String): Any? = try { Parser(s).value() } catch (e: Exception) { null }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            ws()
            return when (val c = s[i]) {
                '{' -> {
                    i++
                    val m = LinkedHashMap<String, Any?>()
                    ws()
                    if (s[i] == '}') { i++; return m }
                    while (true) {
                        ws(); val k = string(); ws(); require(s[i++] == ':')
                        m[k] = value(); ws()
                        if (s[i++] == '}') return m
                    }
                    @Suppress("UNREACHABLE_CODE") m
                }
                '[' -> {
                    i++
                    val l = ArrayList<Any?>()
                    ws()
                    if (s[i] == ']') { i++; return l }
                    while (true) { l.add(value()); ws(); if (s[i++] == ']') return l }
                    @Suppress("UNREACHABLE_CODE") l
                }
                '"' -> string()
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                'n' -> { i += 4; null }
                else -> {
                    val st = i
                    while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
                    require(i > st) { "bad char $c" }
                    s.substring(st, i).toDouble()
                }
            }
        }
        fun string(): String {
            require(s[i++] == '"')
            val sb = StringBuilder()
            while (true) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> when (val e = s[i++]) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                        'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> sb.append(e)
                    }
                    else -> sb.append(c)
                }
            }
        }
    }
}

/**
 * Developer log. Detailed entries are only recorded when [enabled] (dev mode);
 * [info] always goes to the platform sink (stdout / logcat).
 */
class DevLog(val enabled: Boolean, private val sink: (String) -> Unit) {
    private val buf = ArrayDeque<String>()
    private var seq = 0L
    private var table: String? = null
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun info(msg: String) { sink(msg); if (enabled) log("NET", msg, false) }

    fun log(cat: String, msg: String, toSink: Boolean = true) {
        if (!enabled) return
        if (toSink) sink("[$cat] $msg")
        val json: String
        synchronized(this) {
            json = Json.write(mapOf("t" to "log", "seq" to ++seq, "time" to System.currentTimeMillis(), "cat" to cat, "msg" to msg))
            buf.addLast(json)
            if (buf.size > 5000) buf.removeFirst()
        }
        for (l in listeners) l(json)
    }

    /** Live snapshot of the table (all hands and marble positions) for the dev console. */
    fun table(data: Map<String, Any?>) {
        if (!enabled) return
        val json = Json.write(data + ("t" to "table"))
        synchronized(this) { table = json }
        for (l in listeners) l(json)
    }

    fun subscribe(l: (String) -> Unit) {
        val backlog: List<String>
        synchronized(this) { backlog = buf.toList() + listOfNotNull(table); listeners.add(l) }
        for (j in backlog) l(j)
    }

    fun unsubscribe(l: (String) -> Unit) { listeners.remove(l) }
}

class HttpResponse(val status: Int, val type: String, val body: ByteArray)

interface WsHandler {
    fun onOpen(c: WsConn)
    fun onText(c: WsConn, text: String)
    fun onClose(c: WsConn)
}

class WsConn(private val socket: Socket, private val out: OutputStream) {
    @Volatile var open = true

    fun send(text: String) = frame(1, text.toByteArray(Charsets.UTF_8))

    fun frame(opcode: Int, data: ByteArray) {
        if (!open) return
        try {
            synchronized(out) {
                out.write(0x80 or opcode)
                when {
                    data.size < 126 -> out.write(data.size)
                    data.size < 65536 -> { out.write(126); out.write(data.size shr 8); out.write(data.size and 0xff) }
                    else -> { out.write(127); for (s in 7 downTo 0) out.write(((data.size.toLong() shr (8 * s)) and 0xff).toInt()) }
                }
                out.write(data)
                out.flush()
            }
        } catch (e: Exception) { close() }
    }

    fun close() { open = false; try { socket.close() } catch (_: Exception) {} }
}

/** Tiny dependency-free HTTP + WebSocket server (thread per connection; meant for a handful of LAN clients). */
class HttpWsServer(
    private val port: Int,
    private val http: (String) -> HttpResponse?,
    private val ws: (String) -> WsHandler?,
) {
    private var server: ServerSocket? = null
    private val socks = CopyOnWriteArrayList<Socket>()

    fun start() {
        val ss = ServerSocket(port)
        server = ss
        daemon("jackaroo-accept") {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (e: Exception) { break }
                socks.add(s)
                daemon("jackaroo-conn") { try { handle(s) } catch (_: Exception) {} finally { socks.remove(s); try { s.close() } catch (_: Exception) {} } }
            }
        }
    }

    fun stop() {
        try { server?.close() } catch (_: Exception) {}
        for (s in socks) try { s.close() } catch (_: Exception) {}
    }

    private fun daemon(name: String, body: () -> Unit) = Thread(body, name).apply { isDaemon = true; start() }

    private fun handle(s: Socket) {
        s.soTimeout = 15000
        s.tcpNoDelay = true
        val inp = BufferedInputStream(s.getInputStream())
        val out = s.getOutputStream()
        val head = readHead(inp) ?: return
        val lines = head.split("\r\n")
        val parts = lines[0].split(" ")
        if (parts.size < 2) return
        val path = parts[1].substringBefore('?')
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) { val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }

        val key = headers["sec-websocket-key"]
        if (key != null && headers["upgrade"]?.lowercase() == "websocket") {
            val handler = ws(path)
            if (handler == null) { respond(out, HttpResponse(404, "text/plain", "Not found".toByteArray())); return }
            val accept = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
            )
            out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
            out.flush()
            s.soTimeout = 90000 // clients ping every 20 s
            val conn = WsConn(s, out)
            handler.onOpen(conn)
            try { readFrames(inp, conn, handler) } catch (_: Exception) {} finally { conn.close(); handler.onClose(conn) }
            return
        }
        respond(out, (if (parts[0] == "GET") http(path) else null) ?: HttpResponse(404, "text/plain", "Not found".toByteArray()))
    }

    private fun readHead(inp: InputStream): String? {
        val bo = ByteArrayOutputStream()
        var state = 0
        while (bo.size() < 16384) {
            val b = inp.read()
            if (b < 0) return null
            bo.write(b)
            state = when {
                b == '\r'.code && (state == 0 || state == 2) -> state + 1
                b == '\n'.code && (state == 1 || state == 3) -> state + 1
                else -> 0
            }
            if (state == 4) return bo.toString("ISO-8859-1")
        }
        return null
    }

    private fun respond(out: OutputStream, r: HttpResponse) {
        val reason = if (r.status == 200) "OK" else "Not Found"
        out.write(("HTTP/1.1 ${r.status} $reason\r\nContent-Type: ${r.type}\r\nContent-Length: ${r.body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(r.body)
        out.flush()
    }

    private fun readFrames(inp: InputStream, conn: WsConn, handler: WsHandler) {
        val msg = ByteArrayOutputStream()
        while (conn.open) {
            val b0 = inp.read()
            val b1 = inp.read()
            if (b0 < 0 || b1 < 0) return
            var len = (b1 and 0x7f).toLong()
            if (len == 126L) len = ((inp.read() shl 8) or inp.read()).toLong()
            else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or inp.read().toLong() } }
            if (len < 0 || len > 65536) return
            val mask = ByteArray(4)
            if (b1 and 0x80 != 0) readFully(inp, mask)
            val data = ByteArray(len.toInt())
            readFully(inp, data)
            if (b1 and 0x80 != 0) for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (b0 and 0x0f) {
                8 -> return
                9 -> conn.frame(10, data)
                0, 1 -> {
                    msg.write(data)
                    if (msg.size() > 65536) return
                    if (b0 and 0x80 != 0) { val t = msg.toString("UTF-8"); msg.reset(); handler.onText(conn, t) }
                }
            }
        }
    }

    private fun readFully(inp: InputStream, b: ByteArray) {
        var off = 0
        while (off < b.size) {
            val n = inp.read(b, off, b.size - off)
            if (n < 0) throw java.io.EOFException()
            off += n
        }
    }
}
