package ru.topacademy.omni.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit

class OmniApiClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    // Dedicated client with followRedirects = false to capture 302 Set-Cookie headers on change-city
    private val noRedirectClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun login(username: String, password: String): Result<UserSession> = withContext(Dispatchers.IO) {
        try {
            // 1. Initial GET to fetch CSRF token and initial cookies
            val initRequest = Request.Builder()
                .url("$BASE_URL/login/index")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            val (initHtml, initCookies) = client.newCall(initRequest).execute().use { initResponse ->
                val html = initResponse.body?.string() ?: ""
                val cookies = extractCookieHeaders(initResponse)
                html to cookies
            }

            val csrfDoc = Jsoup.parse(initHtml)
            val csrfToken = csrfDoc.select("meta[name=csrf-token]").attr("content")
                .ifEmpty {
                    val match = Regex("name=\"csrf-token\" content=\"([^\"]+)\"").find(initHtml)
                    match?.groupValues?.get(1) ?: ""
                }

            val initCookieHeader = initCookies.joinToString("; ") { it.substringBefore(";") }

            // 2. POST to /auth/login
            val loginPayload = JSONObject().apply {
                put("LoginForm", JSONObject().apply {
                    put("username", username)
                    put("password", password)
                    put("id_city", JSONObject.NULL)
                })
            }

            val loginRequest = Request.Builder()
                .url("$BASE_URL/auth/login")
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("X-CSRF-Token", csrfToken)
                .header("Cookie", initCookieHeader)
                .header("User-Agent", USER_AGENT)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(loginPayload.toString().toRequestBody(jsonMediaType))
                .build()

            val (loginCode, loginSuccessful, loginBody, loginCookies) = client.newCall(loginRequest).execute().use { loginResponse ->
                LoginHttpResult(
                    code = loginResponse.code,
                    isSuccessful = loginResponse.isSuccessful,
                    body = loginResponse.body?.string() ?: "",
                    cookies = extractCookieHeaders(loginResponse)
                )
            }

            val allCookies = (initCookies + loginCookies)
            val mergedCookieMap = mutableMapOf<String, String>()
            for (c in allCookies) {
                val pair = c.substringBefore(";").trim()
                val idx = pair.indexOf('=')
                if (idx != -1) {
                    mergedCookieMap[pair.substring(0, idx).trim()] = pair.substring(idx + 1).trim()
                }
            }
            val baseCookieStr = mergedCookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }

            val loginJson = parseLoginResponseJson(loginSuccessful, loginCode, loginBody)
                .getOrElse { return@withContext Result.failure(it) }
            val isSuccess = loginJson.opt("success").let {
                it == true || (it is Number && it.toInt() != 0) || it == "1" || it == "true"
            }

            if (!isSuccess) {
                val errorMsg = extractLoginErrorMessage(loginJson)
                return@withContext Result.failure(Exception(errorMsg))
            }

            val idLocalHash = loginJson.optString("IdLocalHash", "")

            // 3. Discover branches & parse teacher profile dynamically
            val (parsedTeacherName, branches) = discoverBranchesAndProfile(baseCookieStr, idLocalHash)

            val teacherName = parsedTeacherName.ifEmpty {
                val cleanUser = username.substringBefore("@").replace(".", " ").replace("_", " ")
                cleanUser.split(" ")
                    .filter { it.isNotBlank() }
                    .joinToString(" ") { part -> part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() } }
                    .ifEmpty { "Преподаватель" }
            }

            // 4. Initial branch sessions with authenticated base cookie
            val branchSessions = branches.map {
                BranchSession(
                    cityId = it.first,
                    cityName = it.second,
                    cookieStr = baseCookieStr,
                    idLocalHash = idLocalHash
                )
            }

            val userSession = UserSession(
                username = username,
                cookieStr = baseCookieStr,
                idLocalHash = idLocalHash,
                teacherName = teacherName,
                branches = branchSessions
            )

            Result.success(userSession)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun discoverBranchesAndProfile(cookieStr: String, idLocalHash: String): Pair<String, List<Pair<String, String>>> {
        return try {
            val req = Request.Builder()
                .url("$BASE_URL/")
                .header("Cookie", cookieStr)
                .header("id-local-hash", idLocalHash)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            val html = client.newCall(req).execute().use { resp ->
                resp.body?.string() ?: ""
            }
            val doc = Jsoup.parse(html)

            // Extract teacher name dynamically from profile/header elements or scripts
            var name = ""
            // 1. Check exact user_name class from Omni TOP DOM (e.g. <div class="user_name">ФИО</div>)
            val userNameEl = doc.select(".user_name, div.user_name, .user-name, .teacher-name, .profile-name, .dropdown-user span, a.dropdown-toggle span")
                .firstOrNull { it.text().isNotBlank() }
            if (userNameEl != null) {
                name = userNameEl.text().trim()
            }

            // 2. Check regex in case DOM parser missed it
            if (name.isEmpty()) {
                val match = Regex("""<div[^>]*class=["'][^"']*user_name[^"']*["'][^>]*>\s*([^<]+)\s*</div>""").find(html)
                if (match != null) {
                    name = match.groupValues[1].trim()
                }
            }

            // 3. Check script variables
            if (name.isEmpty()) {
                for (s in doc.select("script")) {
                    val data = s.data()
                    val match = Regex("""["'](?:fio|teacher_name|fullName|user_name)["']\s*:\s*["']([^"']+)["']""").find(data)
                    if (match != null) {
                        name = match.groupValues[1].trim()
                        break
                    }
                }
            }

            // Extract branches from #cityes or changeCity calls
            val branches = mutableListOf<Pair<String, String>>()
            val seen = mutableSetOf<String>()
            val regex = Regex("changeCity\\((\\d+)\\)[^>]*>\\s*([^<]+)\\s*<")
            for (m in regex.findAll(html)) {
                val cityId = m.groupValues[1]
                val cityName = m.groupValues[2].trim()
                if (seen.add(cityId)) {
                    branches.add(cityId to cityName)
                }
            }

            name to branches
        } catch (_: Exception) {
            "" to emptyList()
        }
    }

    suspend fun switchCity(baseCookieStr: String, idLocalHash: String, cityId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$BASE_URL/auth/change-city?city=$cityId")
                .header("Cookie", baseCookieStr)
                .header("id-local-hash", idLocalHash)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$BASE_URL/")
                .header("Origin", BASE_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Accept", "*/*")
                .get()
                .build()

            val newCookieStr = noRedirectClient.newCall(req).execute().use { resp ->
                val code = resp.code
                val location = resp.header("Location") ?: ""
                if (code in listOf(302, 301) && location.contains("login/index")) {
                    throw SessionExpiredException("HTTP $code: Перенаправление на страницу входа")
                }

                val setCookies = extractCookieHeaders(resp)
                val cookieMap = mutableMapOf<String, String>()

                for (c in baseCookieStr.split(";")) {
                    val idx = c.indexOf('=')
                    if (idx != -1) cookieMap[c.substring(0, idx).trim()] = c.substring(idx + 1).trim()
                }
                for (sc in setCookies) {
                    val pair = sc.substringBefore(";")
                    val idx = pair.indexOf('=')
                    if (idx != -1) cookieMap[pair.substring(0, idx).trim()] = pair.substring(idx + 1).trim()
                }
                cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
            }
            Result.success(newCookieStr)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun getActiveCityId(cookieStr: String): String? {
        val match = Regex("""city_id[=:][^;]*%3Bi%3A(\d+)%3B""").find(cookieStr)
            ?: Regex("""city_id[=:][^;]*i:(\d+);""").find(cookieStr)
        return match?.groupValues?.get(1)
    }

    suspend fun fetchSchedule(cookieStr: String, idLocalHash: String, weekOffset: Int): Result<String> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("week", weekOffset)
            }.toString()

            val req = Request.Builder()
                .url("$BASE_URL/schedule/get-schedule")
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Cookie", cookieStr)
                .header("id-local-hash", idLocalHash)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$BASE_URL/")
                .header("Origin", BASE_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string() ?: ""
                checkSessionValid(resp.code, rawBody)
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${resp.code}"))
                }
                val body = normalizeJsonBody(rawBody)
                if (!isValidReadJsonPayload(body)) {
                    return@withContext Result.failure(Exception("Некорректный ответ сервера (не JSON)"))
                }
                Result.success(body)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchTasks(cookieStr: String, idLocalHash: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val payload = "{}"
            val req = Request.Builder()
                .url("$BASE_URL/tasks/not-done-tasks")
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Cookie", cookieStr)
                .header("id-local-hash", idLocalHash)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$BASE_URL/")
                .header("Origin", BASE_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string() ?: ""
                checkSessionValid(resp.code, rawBody)
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${resp.code}"))
                }
                val body = normalizeJsonBody(rawBody)
                if (!isValidReadJsonPayload(body)) {
                    return@withContext Result.failure(Exception("Некорректный ответ сервера (не JSON)"))
                }
                Result.success(body)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchPresents(
        cookieStr: String,
        idLocalHash: String,
        lenta: Int,
        group: String,
        date: String,
        groupId: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("lenta", lenta.toString())
                put("date", date)
                if (groupId.isNotBlank()) {
                    put("group", groupId)
                }
            }.toString()

            val req = Request.Builder()
                .url("$BASE_URL/presents/get-presents")
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Cookie", cookieStr)
                .header("id-local-hash", idLocalHash)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$BASE_URL/")
                .header("Origin", BASE_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string() ?: ""
                checkSessionValid(resp.code, rawBody)
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${resp.code}"))
                }
                val body = normalizeJsonBody(rawBody)
                if (!isValidReadJsonPayload(body)) {
                    return@withContext Result.failure(Exception("Некорректный ответ сервера (не JSON)"))
                }
                Result.success(body)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun postAuthenticatedJson(
        path: String,
        payloadJson: String,
        cookieStr: String,
        idLocalHash: String
    ): Result<String> {
        return try {
            val req = Request.Builder()
                .url("$BASE_URL$path")
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Accept", "application/json, text/plain, */*")
                .header("Cookie", cookieStr)
                .header("id-local-hash", idLocalHash)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$BASE_URL/")
                .header("Origin", BASE_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(payloadJson.toRequestBody(jsonMediaType))
                .build()

            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string() ?: ""
                checkSessionValid(resp.code, rawBody)
                if (!resp.isSuccessful) {
                    return Result.failure(Exception("HTTP ${resp.code}"))
                }
                val body = normalizeJsonBody(rawBody)
                if (resp.code != 204 && !isValidMutationJsonPayload(body)) {
                    return Result.failure(Exception("Некорректный ответ сервера (не JSON)"))
                }
                Result.success(body)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun saveLessonTheme(
        cookieStr: String,
        idLocalHash: String,
        date: String,
        lenta: String,
        group: String,
        theme: String,
        spec: String,
        source: String,
        idBaseSpec: String,
        publicWeekId: String,
        schedule: String,
        scheduleType: String,
        teachType: Int = 0
    ): Result<String> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("date", date)
            put("lenta", lenta)
            put("group", group)
            put("theme", theme)
            put("spec", spec.ifEmpty { JSONObject.NULL })
            put("source", source.ifEmpty { JSONObject.NULL })
            put("id_base_spec", idBaseSpec.ifEmpty { JSONObject.NULL })
            put("public_week_id", publicWeekId.toIntOrNull() ?: JSONObject.NULL)
            put("issue_homework", false)
            put("issue_labwork", false)
            put("schedule", schedule)
            put("scheduleType", scheduleType)
            put("teach_type", teachType)
            put("numberParticipants", JSONObject.NULL)
        }.toString()
        postAuthenticatedJson("/presents/set-theme", payload, cookieStr, idLocalHash)
    }

    suspend fun setStudentAttendance(
        cookieStr: String,
        idLocalHash: String,
        was: Int,
        idVizit: Long,
        idStud: String,
        idSchedule: String,
        primaryTeach: String,
        theme: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val uniqueKey = System.currentTimeMillis().toString()
        val visitObj = JSONObject().apply {
            put("was", was)
            put("vizit", idVizit)
            put("id_stud", idStud)
            put("id_schedule", idSchedule)
            put("primary_teach", primaryTeach.ifEmpty { "0" })
            put("theme", theme)
        }
        val visitsMap = JSONObject().apply {
            put(uniqueKey, visitObj)
        }
        val payload = JSONObject().apply {
            put("visits", visitsMap)
            put("schedule", idSchedule)
        }.toString()
        postAuthenticatedJson("/presents/set-was", payload, cookieStr, idLocalHash)
    }

    suspend fun setAllStudentsPresent(
        cookieStr: String,
        idLocalHash: String,
        lenta: String,
        group: String,
        date: String,
        schedule: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("lenta", lenta)
            put("group", group)
            put("date", date)
            put("schedule", schedule)
        }.toString()
        postAuthenticatedJson("/presents/set-was-all", payload, cookieStr, idLocalHash)
    }

    suspend fun setStudentMark(
        cookieStr: String,
        idLocalHash: String,
        type: Int,
        mark: String,
        idVizit: Long
    ): Result<String> = setAllStudentsMark(
        cookieStr = cookieStr,
        idLocalHash = idLocalHash,
        type = type,
        mark = mark,
        visitIds = listOf(idVizit)
    )

    suspend fun setAllStudentsMark(
        cookieStr: String,
        idLocalHash: String,
        type: Int,
        mark: String,
        visitIds: List<Long>
    ): Result<String> = withContext(Dispatchers.IO) {
        val baseTs = System.currentTimeMillis()
        val marksMap = JSONObject()
        visitIds.forEachIndexed { idx, idVizit ->
            val uniqueKey = (baseTs + idx).toString()
            val markObj = JSONObject().apply {
                put("type", type)
                put("mark", mark)
                put("vizit", idVizit)
            }
            marksMap.put(uniqueKey, markObj)
        }
        val payload = JSONObject().apply {
            put("marks", marksMap)
        }.toString()
        postAuthenticatedJson("/presents/set-mark", payload, cookieStr, idLocalHash)
    }

    suspend fun copyFromPreviousLesson(
        cookieStr: String,
        idLocalHash: String,
        lenta: String,
        group: String,
        spec: String,
        source: String,
        idBaseSpec: String,
        date: String,
        schedule: String,
        onlyAttendance: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("lenta", lenta)
            put("group", group)
            put("spec", spec.ifEmpty { JSONObject.NULL })
            put("source", source.ifEmpty { JSONObject.NULL })
            put("id_base_spec", idBaseSpec.ifEmpty { JSONObject.NULL })
            put("date", date)
            put("schedule", schedule)
            put("only_attendance", onlyAttendance)
        }.toString()
        postAuthenticatedJson("/presents/copy-from-prev", payload, cookieStr, idLocalHash)
    }

    suspend fun fetchMarksSelects(cookieStr: String, idLocalHash: String): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$BASE_URL/auth/get-marks-selects")
                .header("Accept", "application/json, text/plain, */*")
                .header("Cookie", cookieStr)
                .header("id-local-hash", idLocalHash)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$BASE_URL/")
                .header("Origin", BASE_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: "[]"
                checkSessionValid(resp.code, body)
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${resp.code}"))
                }
                val trimmed = normalizeJsonBody(body)
                if (!trimmed.startsWith("[")) {
                    return@withContext Result.success(emptyList())
                }
                val arr = JSONArray(trimmed)
                val marks = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i, "").trim()
                    if (v.isNotEmpty() && v != "-") {
                        marks.add(v)
                    }
                }
                Result.success(marks)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun checkSessionValid(code: Int, body: String) {
        if (code in listOf(302, 401, 403)) {
            throw SessionExpiredException("HTTP $code: Сессия истекла")
        }
        val trimmed = normalizeJsonBody(body)
        if (trimmed.startsWith("<!DOCTYPE", ignoreCase = true) || trimmed.startsWith("<html", ignoreCase = true) || trimmed.contains("login/index")) {
            throw SessionExpiredException("Получена страница входа: сессия истекла")
        }
    }

    private fun extractCookieHeaders(response: Response): List<String> {
        return response.headers("Set-Cookie").ifEmpty { response.headers("set-cookie") }
    }

    private data class LoginHttpResult(
        val code: Int,
        val isSuccessful: Boolean,
        val body: String,
        val cookies: List<String>
    )

    class SessionExpiredException(message: String = "Сессия истекла") : Exception(message)

    companion object {
        private const val BASE_URL = "https://omni.top-academy.ru"
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        internal fun normalizeJsonBody(body: String): String {
            return body.trim().trimStart('\uFEFF').trim()
        }

        internal fun isValidReadJsonPayload(body: String): Boolean {
            val trimmed = normalizeJsonBody(body)
            if (trimmed.isEmpty()) return false
            return try {
                when {
                    trimmed.startsWith("{") -> {
                        val tokener = JSONTokener(trimmed)
                        val value = tokener.nextValue()
                        value is JSONObject && tokener.nextClean() == '\u0000'
                    }
                    trimmed.startsWith("[") -> {
                        val tokener = JSONTokener(trimmed)
                        val value = tokener.nextValue()
                        value is JSONArray && tokener.nextClean() == '\u0000'
                    }
                    else -> false
                }
            } catch (_: Exception) {
                false
            }
        }

        internal fun isValidMutationJsonPayload(body: String): Boolean {
            val trimmed = normalizeJsonBody(body)
            if (trimmed.isEmpty()) return true
            if (trimmed == "true" || trimmed == "false" || trimmed == "1" || trimmed == "0") {
                return true
            }
            return isValidReadJsonPayload(trimmed)
        }

        internal fun parseLoginResponseJson(
            isSuccessful: Boolean,
            code: Int,
            body: String
        ): Result<JSONObject> {
            if (!isSuccessful) {
                return Result.failure(Exception("Ошибка сервера (HTTP $code)"))
            }
            val normalized = normalizeJsonBody(body)
            if (!normalized.startsWith("{")) {
                return Result.failure(Exception("Некорректный ответ сервера при входе"))
            }
            return try {
                val tokener = JSONTokener(normalized)
                val value = tokener.nextValue()
                if (value is JSONObject && tokener.nextClean() == '\u0000') {
                    Result.success(value)
                } else {
                    Result.failure(Exception("Некорректный ответ сервера при входе"))
                }
            } catch (_: Exception) {
                Result.failure(Exception("Некорректный ответ сервера при входе"))
            }
        }

        internal fun extractLoginErrorMessage(loginJson: JSONObject): String {
            if (loginJson.has("error") && !loginJson.isNull("error")) {
                val rawError = loginJson.opt("error")
                when (rawError) {
                    is JSONObject -> {
                        val fieldMsg = rawError.optJSONArray("password")?.optString(0)?.takeIf { it.isNotBlank() }
                            ?: rawError.optJSONArray("username")?.optString(0)?.takeIf { it.isNotBlank() }
                        if (fieldMsg != null) return fieldMsg
                    }
                    is String -> {
                        val s = rawError.trim()
                        if (s.isNotEmpty() && !s.equals("null", ignoreCase = true) &&
                            !s.equals("false", ignoreCase = true) && s != "0"
                        ) {
                            return s
                        }
                    }
                }
            }
            if (loginJson.has("message") && !loginJson.isNull("message")) {
                val msg = loginJson.optString("message", "").trim()
                if (msg.isNotEmpty() && !msg.equals("null", ignoreCase = true)) {
                    return msg
                }
            }
            return "Неверный логин или пароль"
        }
    }
}
