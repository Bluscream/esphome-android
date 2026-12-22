package io.esphome.app.ui

/** The default `web_server: auth:` login for "Web interface" links; blank user = no login in the link. */
data class WebLogin(val user: String = "", val password: String = "") {
    /** `http://[user[:password]@]host[:port]/`, with the login percent-encoded (RFC 3986 userinfo). */
    fun url(host: String, port: Int): String {
        val login = if (user.isBlank()) "" else encode(user) + (if (password.isEmpty()) "" else ":" + encode(password)) + "@"
        val portPart = if (port == HTTP_PORT || port <= 0) "" else ":$port"
        return "http://$login$host$portPart/"
    }

    /** Not data-class toString: the password must never reach a log line. */
    override fun toString(): String = "WebLogin(user=$user, password=${if (password.isEmpty()) "none" else "set"})"

    companion object {
        private const val HTTP_PORT = 80
        private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

        /** RFC 3986 percent-encoding of everything but unreserved characters (UTF-8). */
        fun encode(s: String): String = buildString {
            for (b in s.encodeToByteArray()) {
                val c = (b.toInt() and 0xFF).toChar()
                if (c in UNRESERVED) append(c) else append("%%%02X".format(b.toInt() and 0xFF))
            }
        }
    }
}
