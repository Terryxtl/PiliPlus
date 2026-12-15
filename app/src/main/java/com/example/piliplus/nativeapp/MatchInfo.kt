package com.example.piliplus.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

// Upstream lib/pages/match_info (比赛详情): season and stage, the two teams with the score (VS before
// the start), 看直播 while live or the time otherwise, then the contest's comments. Wide windows put
// the contest beside the comments.

/** Route `match:<id>`. */
@Composable
fun MatchInfoPage(route: String, open: Open, back: () -> Unit) {
    val app = LocalApp.current
    val cid = route.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }
    Column(Modifier.fillMaxSize()) {
        Heading("比赛详情", back)
        if (cid == null) {
            Text("无效的比赛", Modifier.padding(16.dp))
            return@Column
        }
        Load(cid, { listOfNotNull(app.api.guest { matchInfo(cid) }) }) { found ->
            val contest = found.firstOrNull()
            if (contest == null) {
                Text("未找到比赛信息", Modifier.padding(16.dp))
                return@Load
            }
            val layout = rememberWindowLayout()
            TwoPane(layout, Modifier.weight(1f), primaryWeight = .42f,
                primary = { pane -> MatchHeader(contest, open, pane, layout.twoPane) },
                secondary = { pane ->
                    Column(pane) {
                        HorizontalDivider(thickness = 6.dp, color = MaterialTheme.colorScheme.surfaceVariant)
                        ReplyList(cid, MATCH_REPLY_TYPE, open, Modifier.fillMaxWidth().weight(1f))
                    }
                })
        }
    }
}

@Composable
private fun MatchHeader(contest: MatchContest, open: Open, modifier: Modifier, scroll: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column((if (scroll) modifier.verticalScroll(rememberScrollState()) else modifier).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (contest.headline.isNotEmpty()) Text(contest.headline, Modifier.padding(horizontal = 16.dp),
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.Center) {
            contest.home?.let { team ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.TopEnd) { TeamBadge(team) }
            }
            Column(Modifier.padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (contest.home != null) Text(contest.scoreText(), fontSize = 25.sp, fontWeight = FontWeight.Bold)
                else if (contest.seasonLogo.isNotEmpty()) AsyncImage(contest.seasonLogo, contest.season,
                    Modifier.size(50.dp), contentScale = ContentScale.Fit)
                val time = contest.timeText()
                when {
                    contest.status == 2 && contest.liveRoom > 0 ->
                        FilledTonalButton({ open("live:${contest.liveRoom}") }) { Text("看直播") }
                    time.isNotEmpty() -> Text(time, color = colors.outline, style = MaterialTheme.typography.bodySmall)
                }
            }
            contest.away?.let { team ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.TopStart) { TeamBadge(team) }
            }
        }
    }
}

@Composable
private fun TeamBadge(team: MatchTeam) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        val image = Modifier.size(50.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
        if (team.logo.isNotEmpty()) AsyncImage(team.logo, team.title, image, contentScale = ContentScale.Fit)
        else Box(image)
        Text(team.title, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
    }
}
