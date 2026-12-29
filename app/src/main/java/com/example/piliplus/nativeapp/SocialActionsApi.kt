package com.example.piliplus.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import kotlin.random.Random

// lib/http/{dynamics,msg,user,reply}.dart and common/widgets/dialog/report.dart
internal data class PollOption(val index: Int, val text: String, val image: String, val count: Long)
internal data class DynamicPoll(
    val id: Long, val title: String, val description: String, val limit: Int, val deadline: Long,
    val joined: Long, val options: List<PollOption>, val voted: Set<Int>,
) {
    fun open(now: Long) = voted.isEmpty() && now < deadline
}

internal fun parsePoll(data: JSONObject, id: Long): DynamicPoll {
    val info = data.obj("vote_info")
    val options = info.list("options").mapNotNull {
        val index = it.optInt("opt_idx", -1)
        if (index < 0) null else PollOption(index, it.str("opt_desc"), articleImage(it.str("img_url")).orEmpty(),
            it.optLong("cnt").coerceAtLeast(0))
    }
    val limit = info.optInt("choice_cnt", options.size)
    val end = info.optLong("end_time")
    if (id <= 0 || info.socialId("vote_id") != id || options.size < 2 || limit !in 1..options.size ||
        options.distinctBy { it.index }.size != options.size || end <= 0) throw AccountFailure("投票已失效或数据不完整")
    val mine = data.optJSONArray("my_votes") ?: info.optJSONArray("my_votes") ?: JSONArray()
    return DynamicPoll(id, info.str("title").ifBlank { "投票" }, info.str("desc"), limit, end,
        info.optLong("join_num"), options, (0 until mine.length()).map { mine.getInt(it) }.toSet())
}

internal const val POLL_INFO = "/x/vote/vote_info"

internal fun AccountApi.castVote(session: Session, dynamicId: String, poll: DynamicPoll, selected: Set<Int>,
                                 anonymous: Boolean, now: Long = System.currentTimeMillis() / 1000): DynamicPoll {
    if (!poll.open(now)) throw AccountFailure("投票已截止或已参与")
    require(validDynamicId(dynamicId) && dynamicId.toLong() > 0)
    require(selected.size in 1..poll.limit && selected.all { id -> poll.options.any { it.index == id } })
    val body = JSONObject().put("vote_id", poll.id).put("votes", JSONArray(selected.toList()))
        .put("voter_uid", session.mid).put("status", if (anonymous) 1 else 0).put("op_bit", 0)
        .put("dynamic_id", dynamicId.toLong()).put("csrf_token", session.csrf).put("csrf", session.csrf)
    val result = parsePoll(signedJson("/x/vote/do_vote", session, body), poll.id)
    return if (result.voted.isEmpty()) result.copy(voted = selected) else result
}

internal fun DynamicPost.ownedBy(mid: Long) = mid > 0 && author.mid.toLongOrNull() == mid && validDynamicId(id)

internal fun AccountApi.removePost(session: Session, post: DynamicPost) {
    require(post.ownedBy(session.mid))
    signedJson("/x/dynamic/feed/operate/remove", session, JSONObject().put("dyn_id_str", post.id), mapOf("platform" to "web"))
}

internal fun AccountApi.setPostPrivacy(session: Session, post: DynamicPost, onlyMe: Boolean) {
    require(post.ownedBy(session.mid))
    val body = JSONObject().put("object_id", JSONObject().put("dyn_id", post.id).toString())
        .put("action", if (onlyMe) "private_pub" else "public_pub")
    signedJson("/x/dynamic/feed/dyn/private_pub_setting", session, body, mapOf("platform" to "web"))
}

internal fun AccountApi.editPost(session: Session, post: DynamicPost, draft: DynPublish, webKey: String) {
    require(post.ownedBy(session.mid) && post.editable)
    require(draft.publishAt == null && draft.title.length <= DYN_TITLE_LIMIT && draft.pics.size <= DYN_PIC_LIMIT)
    require(draft.contents.any { it.raw.isNotBlank() } || draft.pics.isNotEmpty())
    require(draft.repostId == post.original?.id && (draft.repostId == null || draft.pics.isEmpty()))
    if (webKey.length < 59) throw AccountFailure("缺少编辑所需的请求参数，请重新登录")
    val now = System.currentTimeMillis() / 1000
    val body = dynPublishBody(draft, session.mid, now, Random.nextInt(1000, 10000)).put("dyn_id_str", post.id)
    val request = body.getJSONObject("dyn_req")
    val params = mapOf("platform" to "web", "csrf" to session.csrf,
        "x-bili-device-req-json" to """{"platform":"web","device":"pc","spmid":"333.1368"}""",
        "w_dyn_req.upload_id" to request.getString("upload_id"), "w_dyn_req.meta" to request.getJSONObject("meta").toString())
    // signedJson appends csrf itself. Include it in WBI exactly once.
    val query = signedQuery(params, webKey, now).split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    } - "csrf"
    signedJson("/x/dynamic/feed/edit/dyn", session, body, query)
}

internal val postReasons = mapOf(4 to "垃圾广告", 8 to "引战", 1 to "色情", 5 to "人身攻击", 3 to "违法信息",
    9 to "涉政谣言", 10 to "涉社会事件谣言", 12 to "虚假不实信息", 13 to "违法信息外链", 0 to "其他")
internal val replyReasons = mapOf(9 to "违法违规", 2 to "色情", 10 to "低俗", 12 to "赌博诈骗", 23 to "违法信息外链",
    19 to "涉政谣言", 22 to "虚假不实信息", 20 to "涉社会事件谣言", 7 to "人身攻击", 15 to "侵犯隐私",
    1 to "垃圾广告", 4 to "引战", 5 to "剧透", 3 to "刷屏", 8 to "视频不相关", 18 to "违规抽奖",
    17 to "青少年不良信息", 0 to "其他")

internal data class SocialReport(val reason: Int, val detail: String, val block: Boolean = false) {
    fun valid(reply: Boolean): Boolean = reason in (if (reply) replyReasons else postReasons) &&
        (detail.isNotBlank() || (reason != 0 && reason != 22))
}

// If the second request fails, never invite another submission of the accepted report.
internal enum class PostReportResult(val message: String) {
    REPORTED("举报成功"), BLOCKED("举报成功，已拉黑该用户"), CHECK_BLOCK("举报已提交，拉黑结果未确认，请在黑名单管理中核对")
}

internal fun AccountApi.reportPost(session: Session, post: DynamicPost, report: SocialReport): PostReportResult {
    require(validDynamicId(post.id) && report.valid(false))
    val mid = post.author.mid.toLong()
    require(mid > 0 && mid != session.mid)
    signed("/x/dynamic/feed/dynamic_report/add", session, mapOf("csrf" to session.csrf),
        mapOf("accused_uid" to mid, "dynamic_id" to post.id, "reason_type" to report.reason,
            "reason_desc" to report.detail.trim()))
    if (!report.block) return PostReportResult.REPORTED
    return try {
        signed("/x/relation/modify", session, form = mapOf("fid" to mid, "act" to 5, "re_src" to 11))
        PostReportResult.BLOCKED
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Expired) {
        throw e
    } catch (e: java.io.IOException) {
        PostReportResult.CHECK_BLOCK
    } catch (e: org.json.JSONException) {
        PostReportResult.CHECK_BLOCK
    }
}

internal fun AccountApi.blockCommentAuthor(session: Session, mid: Long) {
    require(mid > 0 && mid != session.mid)
    signed("/x/relation/modify", session, form = mapOf("fid" to mid, "act" to 5, "re_src" to 11))
}

internal enum class ReplyOperation(val label: String, val path: String) {
    PIN("置顶评论", "top"), UNPIN("取消置顶", "top"), REMOVE("删除评论", "del"), REPORT("举报评论", "report")
}

internal fun AccountApi.manageReply(session: Session, oid: Long, type: Int, reply: Reply,
                                    operation: ReplyOperation, report: SocialReport? = null) {
    require(oid > 0 && type > 0 && reply.id > 0)
    val form = mutableMapOf<String, Any>("oid" to oid, "type" to type, "rpid" to reply.id)
    when (operation) {
        ReplyOperation.PIN, ReplyOperation.UNPIN -> {
            require(reply.root == 0L)
            form["action"] = if (operation == ReplyOperation.PIN) 1 else 0
        }
        ReplyOperation.REMOVE -> Unit
        ReplyOperation.REPORT -> {
            val mid = reply.mid.toLongOrNull() ?: 0
            require(report != null && report.valid(true) && mid > 0 && mid != session.mid)
            form += mapOf("add_blacklist" to report.block, "gaia_source" to "main_h5", "platform" to "android",
                "reason" to report.reason, "scene" to "main")
            if (report.detail.isNotBlank()) form["content"] = report.detail.trim()
        }
    }
    signed("/x/v2/reply/${operation.path}", session, form = form)
}

internal suspend fun <T> PiliApp.socialRead(active: Active, block: AccountApi.(Session) -> T) =
    cancellableCalls { started -> accounts.scoped(active) { observing(started).block(it) } }

internal const val FOLLOWEE_VOTES = "/vote_svr/v1/vote_svr/followee_votes"
internal data class FolloweeVote(val user: DynamicUser, val choices: String, val time: Long)

internal fun AccountApi.followeeVotes(session: Session, poll: DynamicPoll): List<FolloweeVote> {
    val data = signed(FOLLOWEE_VOTES, session, mapOf("vote_id" to poll.id), host = "https://api.vc.bilibili.com")
    val options = poll.options.associateBy { it.index }
    return data.list("votes").mapNotNull { row ->
        val uid = row.socialId("uid").takeIf { it > 0 } ?: return@mapNotNull null
        val votes = row.optJSONArray("votes") ?: return@mapNotNull null
        val choices = (0 until votes.length()).mapNotNull { votes.optString(it).toIntOrNull() }
            .distinct().mapNotNull { options[it]?.text }.filter(String::isNotBlank)
        if (choices.isEmpty()) return@mapNotNull null
        val user = DynamicUser(row.str("name").ifBlank { uid.toString() }, uid.toString(),
            articleImage(row.str("face")).orEmpty())
        FolloweeVote(user, choices.joinToString("、"), row.optLong("ctime"))
    }.distinctBy { it.user.mid }
}
