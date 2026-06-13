// LinkedIn Email Finder — Kotlin (JVM, java.net.http; JSON read with targeted
// regex, so there are no third-party dependencies).
// Resolves the email behind a LinkedIn URL via Tomba /linkedin, then MASKS it.
// Valid-only: prints a result ONLY when the email is verified `valid`.
//
//   kotlinc LinkedinEmailFinder.kt -include-runtime -d lef.jar
//   java -jar lef.jar https://www.linkedin.com/in/alex-maccaw-ab592978
//   cat examples/linkedin-urls.txt | java -jar lef.jar
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.system.exitProcess

const val API = "https://api.tomba.io/v1/linkedin"
const val UA = "linkedin-email-finder/0.1.0 (+https://github.com/tomba-io)"

// Overlay for .env values (System.getenv is read-only; env wins).
val envOverlay = HashMap<String, String>()

// .env autoload: walk up from CWD to the nearest .env; set-if-absent.
fun loadDotenv() {
    var dir: File? = File("").absoluteFile
    while (dir != null) {
        val p = File(dir, ".env")
        if (p.isFile) {
            for (raw in p.readLines()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || !line.contains("=")) continue
                val i = line.indexOf('=')
                val k = line.substring(0, i).trim()
                var v = line.substring(i + 1).trim()
                if (v.length >= 2 && v[0] == v[v.length - 1] && (v[0] == '"' || v[0] == '\'')) {
                    v = v.substring(1, v.length - 1)
                }
                if (System.getenv(k) == null && !envOverlay.containsKey(k)) envOverlay[k] = v
            }
            return
        }
        dir = dir.parentFile
    }
}

fun env(key: String): String = (System.getenv(key) ?: envOverlay[key] ?: "").trim()

fun mask(email: String): String {
    val at = email.lastIndexOf('@')
    if (at < 0) return email
    val local = email.substring(0, at)
    val domain = email.substring(at + 1)
    if (local.length <= 2) return "$local@$domain"
    return local[0] + "•".repeat(local.length - 2) + local[local.length - 1] + "@" + domain
}

fun str(json: String, key: String): String {
    val m = Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)
    return m?.groupValues?.get(1)?.replace("\\/", "/") ?: ""
}

fun num(json: String, key: String): String? =
    Regex("\"$key\"\\s*:\\s*(-?\\d+)").find(json)?.groupValues?.get(1)

fun jsonEscape(s: String): String {
    val sb = StringBuilder()
    for (c in s) when (c) {
        '"' -> sb.append("\\\"")
        '\\' -> sb.append("\\\\")
        '\n' -> sb.append("\\n")
        '\r' -> sb.append("\\r")
        '\t' -> sb.append("\\t")
        else -> sb.append(c)
    }
    return sb.toString()
}

fun field(key: String, value: String?): String =
    "\"$key\":" + if (value == null) "null" else "\"${jsonEscape(value)}\""

// Returns the JSON line for a valid result, or null when not verified `valid`.
fun find(client: HttpClient, url: String, key: String, secret: String): String? {
    val req = HttpRequest.newBuilder()
        .uri(URI.create("$API?url=" + URLEncoder.encode(url, "UTF-8")))
        .header("X-Tomba-Key", key)
        .header("X-Tomba-Secret", secret)
        .header("User-Agent", UA)
        .header("Accept", "application/json")
        .timeout(Duration.ofSeconds(30))
        .GET().build()
    val body = client.send(req, HttpResponse.BodyHandlers.ofString()).body()
    val d = body.indexOf("\"data\"")
    val data = if (d >= 0) body.substring(d) else body

    val email = str(data, "email")
    var name = str(data, "full_name")
    if (name.isEmpty()) name = (str(data, "first_name") + " " + str(data, "last_name")).trim()
    val company = str(data, "company")
    val position = str(data, "position")
    val score = num(data, "score")
    val status = str(data, "status")

    val found = email.isNotEmpty()
    // Valid-only: skip unless the email is verified `valid`.
    if (!(found && status == "valid")) return null

    val sb = StringBuilder("{")
    sb.append(field("linkedin", url)).append(",")
    sb.append("\"found\":true,")
    sb.append(field("email", mask(email))).append(",")
    sb.append(field("name", if (name.isEmpty()) null else name)).append(",")
    sb.append(field("company", if (company.isEmpty()) null else company)).append(",")
    sb.append(field("position", if (position.isEmpty()) null else position)).append(",")
    sb.append("\"score\":").append(score ?: "null").append(",")
    sb.append(field("status", status))
    return sb.append("}").toString()
}

fun main(args: Array<String>) {
    loadDotenv()
    val key = env("TOMBA_KEY")
    val secret = env("TOMBA_SECRET")
    if (key.isEmpty() || secret.isEmpty()) {
        System.err.println("error: TOMBA_KEY and TOMBA_SECRET must be set (env or .env). Get a free key at https://app.tomba.io")
        exitProcess(1)
    }
    val urls = ArrayList(args.toList())
    if (urls.isEmpty() && System.console() == null) {
        generateSequence(::readlnOrNull).forEach { val t = it.trim(); if (t.isNotEmpty()) urls.add(t) }
    }
    if (urls.isEmpty()) {
        System.err.println("usage: java -jar lef.jar <linkedin-url> [...]  (or pipe URLs on stdin)")
        exitProcess(1)
    }
    val out = java.io.PrintStream(System.out, true, "UTF-8")
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build()
    for (url in urls) {
        try {
            val line = find(client, url, key, secret)
            if (line != null) out.println(line) else System.err.println("# no valid email for $url")
        } catch (e: Exception) {
            System.err.println("# error $url: ${e.message}")
        }
    }
}
