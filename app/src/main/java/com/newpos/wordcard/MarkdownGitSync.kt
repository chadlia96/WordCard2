package com.newpos.wordcard

import android.content.Context
import android.util.Log
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheEditor
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.RefUpdate
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.storage.file.WindowCacheConfig
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate.Status
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.filter.AndTreeFilter
import org.eclipse.jgit.treewalk.filter.PathFilter
import org.eclipse.jgit.treewalk.filter.TreeFilter

internal const val MARKDOWN_GIT_LOG_TAG = "MarkdownGitSync"

internal object MarkdownGitSync {
    data class Result(val downloaded: Int, val uploaded: Int)

    private const val DIRECTORY = "markdown"
    private const val TIMEOUT_SECONDS = 30
    private val syncLock = Mutex()

    private val jgitConfigured = lazy {
        WindowCacheConfig().apply {
            // Android has no JMX platform server.
            setExposeStatsViaJmx(false)
        }.install()
    }

    suspend fun sync(context: Context, url: String, username: String, token: String): Result =
        withContext(Dispatchers.IO) {
            syncLock.withLock {
                val notes = BasicKnowledgeNotes(context)
                if (GiteeMarkdownSync.isGiteeUrl(url)) {
                    return@withLock GiteeMarkdownSync(url, token).sync(notes)
                }
                jgitConfigured.value
                val credentials = token.takeIf { it.isNotEmpty() }
                    ?.let { UsernamePasswordCredentialsProvider(username, it) }
                Log.d(MARKDOWN_GIT_LOG_TAG, "Creating temporary repository (authenticated=${credentials != null})")
                val temp = Files.createTempDirectory(context.cacheDir.toPath(), "markdown-git-").toFile()
                try {
                    Log.d(MARKDOWN_GIT_LOG_TAG, "Cloning remote Git repository")
                    Git.cloneRepository().setURI(url).setDirectory(temp).setBare(true)
                        .setNoTags().setTimeout(TIMEOUT_SECONDS).setCredentialsProvider(credentials)
                        .call().use { git ->
                            ensureActive()
                            val repository = git.repository
                            val branch = repository.fullBranch
                            val headId = repository.resolve(Constants.HEAD)
                            if (branch == null || !branch.startsWith(Constants.R_HEADS) || headId == null) {
                                throw IOException("Git repository has no initialized default branch")
                            }

                            Log.d(MARKDOWN_GIT_LOG_TAG, "Comparing local and remote Markdown files on $branch")
                            RevWalk(repository).use { walk ->
                                val head = walk.parseCommit(headId)
                                walk.setRewriteParents(false)
                                TreeWalk.forPath(repository, DIRECTORY, head.tree)?.use { directory ->
                                    if (!directory.isSubtree) throw IOException("markdown is not a directory")
                                }
                                val index = DirCache.read(walk.objectReader, head.tree)
                                val remoteEntries = (0 until index.entryCount).map(index::getEntry)
                                    .filter { it.pathString.startsWith("$DIRECTORY/") }
                                    .groupBy { it.pathString.removePrefix("$DIRECTORY/").substringBefore('/') }
                                val names = (notes.files().map { it.name } + remoteEntries.keys).toSortedSet()
                                val uploads = mutableMapOf<String, ByteArray>()
                                var downloaded = 0
                                for (name in names) {
                                    ensureActive()
                                    if (!name.endsWith(".md", ignoreCase = true)) continue
                                    val path = "$DIRECTORY/$name"
                                    val entry = remoteEntries[name]?.singleOrNull()?.takeIf { it.pathString == path }
                                    val mode = entry?.fileMode
                                    if (remoteEntries.containsKey(name) &&
                                        mode != FileMode.REGULAR_FILE && mode != FileMode.EXECUTABLE_FILE
                                    ) continue

                                    val remote = entry?.let {
                                        walk.reset()
                                        walk.treeFilter = AndTreeFilter.create(PathFilter.create(path), TreeFilter.ANY_DIFF)
                                        walk.markStart(head)
                                        val modifiedAt = (walk.next() ?: head).commitTime * 1000L
                                        val content = repository.open(it.objectId, Constants.OBJ_BLOB).bytes
                                        BasicKnowledgeNotes.RemoteNote(content, modifiedAt)
                                    }
                                    val change = notes.reconcile(name, remote)
                                    if (change.downloaded) downloaded++
                                    if (credentials != null && change.upload != null) uploads[path] = change.upload
                                }
                                ensureActive()
                                Log.d(MARKDOWN_GIT_LOG_TAG, "Compared notes: downloaded=$downloaded, pending uploads=${uploads.size}")
                                if (credentials != null && uploads.isNotEmpty()) {
                                    push(git, branch, headId, index, uploads, credentials)
                                }
                                Result(downloaded, uploads.size)
                            }
                        }
                } finally {
                    temp.deleteRecursively()
                }
            }
        }

    private fun push(
        git: Git,
        branch: String,
        head: ObjectId,
        index: DirCache,
        uploads: Map<String, ByteArray>,
        credentials: UsernamePasswordCredentialsProvider
    ) {
        Log.d(MARKDOWN_GIT_LOG_TAG, "Building commit for ${uploads.size} Markdown files")
        val repository = git.repository
        val commit = repository.newObjectInserter().use { inserter ->
            val editor = index.editor()
            for ((path, content) in uploads) {
                val objectId = inserter.insert(Constants.OBJ_BLOB, content)
                editor.add(object : DirCacheEditor.PathEdit(path) {
                    override fun apply(entry: DirCacheEntry) {
                        if (entry.rawMode == 0) entry.fileMode = FileMode.REGULAR_FILE
                        entry.setObjectId(objectId)
                    }
                })
            }
            editor.finish()
            val identity = PersonIdent("WordCard", "wordcard@users.noreply.github.com")
            val builder = CommitBuilder().apply {
                setTreeId(index.writeTree(inserter))
                setParentId(head)
                author = identity
                committer = identity
                message = "Sync Markdown notes from WordCard"
            }
            inserter.insert(builder).also { inserter.flush() }
        }
        val update = repository.updateRef(branch).apply {
            setExpectedOldObjectId(head)
            setNewObjectId(commit)
        }
        val status = update.update()
        if (status != RefUpdate.Result.FAST_FORWARD) throw IOException("Cannot update local Git branch: $status")

        Log.d(MARKDOWN_GIT_LOG_TAG, "Pushing Markdown commit to $branch")
        val updates = git.push().setRemote("origin").setRefSpecs(RefSpec("$branch:$branch"))
            .setTimeout(TIMEOUT_SECONDS).setCredentialsProvider(credentials).call()
            .flatMap { it.remoteUpdates }
        if (updates.isEmpty()) throw IOException("Git push returned no ref status")
        val rejected = updates.filter { it.status != Status.OK && it.status != Status.UP_TO_DATE }
        if (rejected.isNotEmpty()) {
            val details = rejected.joinToString { "${it.remoteName}: ${it.status} ${it.message.orEmpty()}".trimEnd() }
            throw IOException("Git server rejected the push: $details")
        }
    }
}
