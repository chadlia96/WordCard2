package com.newpos.wordcard

import android.net.Uri
import android.util.Base64
import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal class GiteeMarkdownSync(url: String, private val token: String) {
    private val repository = repositoryPath(url) ?: throw IOException("Expected a Gitee repository URL")
    private val apiUrl = "https://gitee.com/api/v5/repos/${Uri.encode(repository[0])}/${Uri.encode(repository[1])}"

    suspend fun sync(notes: BasicKnowledgeNotes): MarkdownGitSync.Result {
        val branch = JSONObject(request("GET", "")).getString("default_branch")
        Log.d(MARKDOWN_GIT_LOG_TAG, "Reading Gitee Markdown files on $branch (hasToken=${token.isNotEmpty()})")
        val head = commits(branch).optJSONObject(0)?.getString("sha")
            ?: throw IOException("Gitee repository has no commits on the default branch")
        val listing = request("GET", "/contents/markdown", mapOf("ref" to head), missingResponse = "[]")
        val entries = JSONArray(listing)
        val remoteFiles = (0 until entries.length()).map(entries::getJSONObject).associateBy { it.getString("name") }
        val names = (notes.files().map { it.name } + remoteFiles.keys).toSortedSet()
        var downloaded = 0
        var uploaded = 0
        var unchanged = 0
        var skippedWithoutToken = 0
        for (name in names) {
            currentCoroutineContext().ensureActive()
            if (!name.endsWith(".md", ignoreCase = true) || '/' in name || '\u0000' in name) continue
            val entry = remoteFiles[name]
            if (entry != null && entry.getString("type") != "file") continue
            val path = "markdown/$name"
            val endpoint = "/contents/markdown/${Uri.encode(name)}"
            val remote = entry?.let { readNote(endpoint, path, head) }
            val change = notes.reconcile(name, remote)
            val content = change.upload
            when {
                change.downloaded -> downloaded++
                content == null -> unchanged++
                token.isEmpty() -> skippedWithoutToken++
                else -> {
                    currentCoroutineContext().ensureActive()
                    writeNote(endpoint, branch, content, entry?.getString("sha"))
                    uploaded++
                }
            }
        }
        Log.d(MARKDOWN_GIT_LOG_TAG, "Gitee comparison complete: unchanged=$unchanged, skippedWithoutToken=$skippedWithoutToken")
        return MarkdownGitSync.Result(downloaded, uploaded)
    }

    private fun readNote(endpoint: String, path: String, head: String): BasicKnowledgeNotes.RemoteNote {
        val file = JSONObject(request("GET", endpoint, mapOf("ref" to head)))
        if (file.getString("type") != "file" || file.getString("encoding") != "base64") {
            throw IOException("Gitee returned unsupported file content for $path")
        }
        val content = Base64.decode(file.getString("content"), Base64.DEFAULT)
        val latest = commits(head, path).optJSONObject(0)?.getJSONObject("commit")
            ?: throw IOException("Gitee returned no commit history for $path")
        val date = latest.getJSONObject("committer").getString("date")
        return BasicKnowledgeNotes.RemoteNote(content, OffsetDateTime.parse(date).toInstant().toEpochMilli())
    }

    private fun commits(ref: String, path: String? = null): JSONArray {
        val query = mutableMapOf("sha" to ref, "per_page" to "1")
        if (path != null) query["path"] = path
        return JSONArray(request("GET", "/commits", query))
    }

    private fun writeNote(endpoint: String, branch: String, content: ByteArray, sha: String?) {
        val body = JSONObject()
            .put("access_token", token)
            .put("branch", branch)
            .put("content", Base64.encodeToString(content, Base64.NO_WRAP))
            .put("message", "Sync Markdown note from WordCard")
        if (sha != null) body.put("sha", sha)
        request(if (sha == null) "POST" else "PUT", endpoint, body = body)
    }

    private fun request(
        method: String,
        endpoint: String,
        query: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
        missingResponse: String? = null
    ): String {
        val uri = Uri.parse(apiUrl + endpoint).buildUpon()
        for ((key, value) in query) uri.appendQueryParameter(key, value)
        if (method == "GET" && token.isNotEmpty()) uri.appendQueryParameter("access_token", token)
        val connection = URL(uri.build().toString()).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            if (missingResponse != null && status == HttpURLConnection.HTTP_NOT_FOUND) return missingResponse
            if (status !in 200..299) {
                throw IOException("Gitee API $method ${endpoint.ifEmpty { "/repos/{owner}/{repo}" }} failed: HTTP $status")
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val TIMEOUT_MILLIS = 30_000

        fun isGiteeUrl(url: String): Boolean = Uri.parse(url).let {
            it.scheme.equals("https", ignoreCase = true) && it.host.equals("gitee.com", ignoreCase = true)
        }

        fun repositoryPath(url: String): List<String>? {
            if (!isGiteeUrl(url)) return null
            val segments = Uri.parse(url).pathSegments
            if (segments.size != 2) return null
            val path = listOf(segments[0], segments[1].removeSuffix(".git"))
            return path.takeIf { parts -> parts.all { it.isNotBlank() && it != "." && it != ".." && '/' !in it } }
        }
    }
}
