package jackaroo.server

/** Desktop runner (for development without a phone). Flags: --dev  --port=8080  --humans=1..4  --teams=together|versus (two humans: partners or opponents)  --bot-delay=2400 */
fun main(args: Array<String>) {
    val dev = "--dev" in args
    val port = args.firstOrNull { it.startsWith("--port=") }?.substringAfter('=')?.toIntOrNull() ?: 8080
    val humans = args.firstOrNull { it.startsWith("--humans=") }?.substringAfter('=')?.toIntOrNull() ?: 1
    val delay = args.firstOrNull { it.startsWith("--bot-delay=") }?.substringAfter('=')?.toLongOrNull() ?: 2400L
    val together = args.firstOrNull { it.startsWith("--teams=") }?.substringAfter('=') != "versus"
    val server = GameServer(port, dev, humans, together, delay) { println(it) }
    server.start()
    for (ip in listOf("localhost") + GameServer.localAddresses()) {
        println("Play:        http://$ip:$port/")
        if (dev) println("Dev console: http://$ip:$port/dev")
    }
    Thread.currentThread().join()
}
