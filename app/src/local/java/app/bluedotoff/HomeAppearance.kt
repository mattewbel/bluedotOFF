@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package app.bluedotoff

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class HomeStyle(val id: String, val label: String) {
    CLASSIC("classic", "클래식"), STATUS("status", "상태 중심"), SEA("sea", "윤슬"), CAT("cat", "고양이");

    companion object {
        fun saved(context: Context): HomeStyle? {
            val id = context.getSharedPreferences(HolidayIcon.PREFERENCES, 0).getString("home", null) ?: return null
            return entries.firstOrNull { it.id == id } ?: CLASSIC
        }
    }
}
internal enum class HomeScene { RETURNED, CHECKING, HIDDEN, EMPTY, IDLE }

internal fun homeScene(m: UiModel, overview: HomeOverview = HomeOverview(m)): HomeScene = when {
    m.journalProblem || overview.direct.isNotEmpty() -> HomeScene.IDLE
    m.welcomeHome(overview) -> HomeScene.EMPTY
    overview.refreshing -> HomeScene.CHECKING
    overview.manual > 0 -> HomeScene.RETURNED
    overview.retrying -> HomeScene.CHECKING
    overview.current && overview.total > 0 && overview.confirmed == overview.total -> HomeScene.HIDDEN
    else -> HomeScene.IDLE
}

/** Separate preferences, never used as a prerequisite for setup, recovery, or an operation. */
internal class Appearance(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(HolidayIcon.PREFERENCES, 0)
    private val saved = HomeStyle.saved(app)
    var style by mutableStateOf(saved ?: HomeStyle.CLASSIC)
        private set
    var firstChoice by mutableStateOf(saved == null)
        private set

    fun choose(value: HomeStyle) {
        prefs.edit { putString("home", value.id) }
        val changed = style != value
        style = value
        firstChoice = false
        if (changed) StatusWidget.update(app)
    }

}

// The app update row follows the artwork. Only notices above it interrupt the sky.
internal fun UiModel.unbrokenSky() = !journalProblem && !firmwareNotice &&
    updateCard==null && !pairingExpired && compatibility!=app.bluedotoff.core.SetupFlow.OS_CHANGED &&
    compatibility!=app.bluedotoff.adb.AutoBlocker.MESSAGE &&
    !(backgroundWatch && !watchRunning && !(watchStarting && watchDebuggingReady))

/** A dim reflection is only appropriate for an intact, previously verified set.
 * Keep failed checks, recovery notices, and unconfirmed records in their own states. */
internal fun UiModel.canShowLastSea(overview: HomeOverview): Boolean =
    !connected && !journalProblem && !lastCheckFailed && !readRetryInterrupted && !busy &&
        !firmwareNotice && !pairingExpired && !(backgroundWatch && !watchRunning) &&
        overview.total > 0 && overview.confirmed == overview.total && overview.direct.isEmpty() &&
        homeScene(this,overview) == HomeScene.IDLE

internal val LocalAppearance = staticCompositionLocalOf<Appearance?> { null }

@Composable internal fun homeText(label: String) = UiText.text(LocalContext.current, label)
@Composable internal fun PeekingMark(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.peek_symbol), null, modifier)
}

// Monochrome peeking mark from the illustrated headers. Eye openings show the sky.
@Composable internal fun IllustratedMark(ink:Color,modifier:Modifier) {
    Canvas(modifier) {
        val u=size.minDimension/22f
        val head=Path().apply {
            fillType=PathFillType.EvenOdd
            moveTo(3f*u,14f*u)
            cubicTo(2f*u,2f*u,20f*u,2f*u,19f*u,14f*u)
            close()
            for(x in listOf(10f,14f))addRoundRect(androidx.compose.ui.geometry.RoundRect(
                x*u,9f*u,(x+2f)*u,13f*u,androidx.compose.ui.geometry.CornerRadius(u)))
        }
        drawPath(head,ink)
        drawCircle(ink,1.3f*u,Offset(18.5f*u,5f*u))
        drawLine(ink,Offset(1.5f*u,16.6f*u),Offset(20.5f*u,16.6f*u),1.45f*u,StrokeCap.Round)
    }
}

@Composable internal fun FirstThemeChoice() {
    val appearance = LocalAppearance.current ?: return
    if (!appearance.firstChoice) return
    var picking by rememberSaveable { mutableStateOf(false) }
    if (picking) ThemePickerDialog(appearance) { picking = false }
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { picking = true }) { Text(homeText("테마 둘러보기")) }
        TextButton(onClick = { appearance.choose(appearance.style) }) { Text(homeText("나중에")) }
    }
}

internal fun catSky(dark: Boolean) = if (dark) Color(0xffefb952) else Color(0xffffe497)

@Composable private fun Signal(scene: HomeScene) {
    val color = MaterialTheme.colorScheme.primary
    if (scene == HomeScene.RETURNED) PeekingMark(Modifier.size(72.dp))
    else Canvas(Modifier.size(72.dp)) {
        val r = size.minDimension / 2f
        val pen = r * .105f
        drawCircle(color.copy(alpha = .10f), r)
        fun p(x: Float, y: Float) = Offset(center.x + r*x, center.y + r*y)
        fun line(a: Offset, b: Offset) = drawLine(color, a, b, pen, StrokeCap.Round)
        when (scene) {
            HomeScene.HIDDEN -> { line(p(-.44f,0f),p(-.11f,.32f)); line(p(-.11f,.32f),p(.46f,-.31f)) }
            HomeScene.CHECKING -> {
                drawCircle(color, r*.6f, style = Stroke(pen*.75f))
                line(center,p(0f,-.35f));line(center,p(.26f,.14f))
            }
            HomeScene.EMPTY -> { line(p(-.4f,0f),p(.4f,0f));line(p(0f,-.4f),p(0f,.4f)) }
            else -> for(i in -1..1)drawCircle(color,r*.1f,p(.36f*i,0f))
        }
    }
}

@Composable internal fun homeActionsFit(width:Int):Boolean {
    // Add uses 20+6+2×10 dp, Restore 18+6+2×8 dp. Allow for pixel rounding.
    val measurer=androidx.compose.ui.text.rememberTextMeasurer()
    val type=MaterialTheme.typography.titleMedium.copy(fontWeight=FontWeight.Bold)
    val density=LocalDensity.current
    val space=(width-with(density){10.dp.roundToPx()})/2
    fun fits(text:String)=measurer.measure(text,type,softWrap=false).size.width+
        with(density){48.dp.roundToPx()}<=space
    return fits(homeText("앱 추가")) && fits(homeText("앱 복원"))
}

@Composable internal fun LargeIllustratedActions(add:@Composable ()->Unit, restore:@Composable ()->Unit) {
    // Match each existing layout: Restore first in a row, Add first in a column.
    BoxWithConstraints(Modifier.fillMaxWidth()){
        if(homeActionsFit(constraints.maxWidth)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Box(Modifier.weight(1f)){restore()}
                Box(Modifier.weight(1f)){add()}
            }
        }else Column(verticalArrangement=Arrangement.spacedBy(6.dp)){add();restore()}
    }
}

/** Illustrations are decorative. Headline and counts use the same decision as Classic. */
@Composable internal fun IllustratedStatus(style: HomeStyle, m: UiModel, overview: HomeOverview, sky:SeaLight?,
                                          offlineArt:Boolean, compactViewport:Dp?) {
    HomeArtwork(style,homeScene(m,overview),overview.headline,overview.summary,ValueAnimator.areAnimatorsEnabled(),sky,
        offlineArt=offlineArt,compactViewport=compactViewport)
}

/** Korean can break at any syllable. Keep short words with their particles when the
 * illustration leaves a narrow column. Let Android handle a single very long word,
 * and expose the original label to screen readers regardless of wrapping. */
@Composable internal fun ArtworkText(label: String, ink: Color, align: TextAlign, typography: androidx.compose.ui.text.TextStyle,
                                     balanceLastLine: Boolean = true) {
    val value = homeText(label)
    if (' ' !in value || value.none { it in '가'..'힣' }) {
        Text(value, Modifier.fillMaxWidth(), color = ink, textAlign = align, style = typography)
        return
    }
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val copy = remember(value, width, measurer, typography, balanceLastLine) {
            val lines = mutableListOf<String>()
            var line = ""
            for (word in value.split(" ")) {
                val next = if (line.isEmpty()) word else "$line $word"
                if (line.isNotEmpty() && measurer.measure(next, style = typography, softWrap = false).size.width > width) {
                    lines.add(line)
                    line = word
                } else line = next
            }
            // A single word on the last line is especially distracting on the first visit.
            // Rebalance only if neither line gets longer than the available width.
            if(balanceLastLine && lines.isNotEmpty() && ' ' !in line && ' ' in lines.last()){
                val previous=lines.last()
                val moved=previous.substringAfterLast(' ')+" "+line
                if(measurer.measure(moved,style=typography,softWrap=false).size.width<=width){
                    lines[lines.lastIndex]=previous.substringBeforeLast(' ')
                    line=moved
                }
            }
            (lines + line).joinToString("\n")
        }
        Text(copy, Modifier.fillMaxWidth().clearAndSetSemantics { text = androidx.compose.ui.text.AnnotatedString(value) },
            color = ink, textAlign = align, style = typography)
    }
}

@Composable internal fun HomeArtwork(style: HomeStyle, scene: HomeScene, headline: String, summary: String?, motion: Boolean,
                                    sky: SeaLight? = null, offlineArt:Boolean=false, compactViewport:Dp?=null) {
    val dark = isSystemInDarkTheme()
    val big = LocalDensity.current.fontScale >= 1.3f
    val colors = MaterialTheme.colorScheme
    @Composable fun Copy(ink: Color, align: TextAlign, modifier: Modifier = Modifier) {
        Column(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            ArtworkText(headline, ink, align, (when {
                    style==HomeStyle.SEA -> MaterialTheme.typography.titleLarge.copy(
                        fontSize=if(scene==HomeScene.RETURNED || scene==HomeScene.CHECKING)22.sp else 25.sp,
                        lineHeight=31.sp,letterSpacing=(-.65).sp)
                    style==HomeStyle.CAT && !big -> MaterialTheme.typography.headlineLarge.copy(fontSize=31.sp,lineHeight=39.sp,letterSpacing=(-.75).sp)
                    big -> MaterialTheme.typography.titleLarge
                    else -> MaterialTheme.typography.headlineSmall
                }).copy(lineBreak=androidx.compose.ui.text.style.LineBreak.Heading, fontWeight=FontWeight.Bold))
            summary?.let {
                ArtworkText(it, ink.copy(alpha = if(style==HomeStyle.SEA)1f else .88f), align, (if(style==HomeStyle.CAT)MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium).copy(lineBreak=androidx.compose.ui.text.style.LineBreak.Heading))
            }
        }
    }
    when (style) {
        HomeStyle.STATUS -> Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Signal(scene)
            Copy(colors.onSurface, TextAlign.Center)
        }
        HomeStyle.SEA -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            val light=sky ?: seaLight(scene,dark,motion)
            val ink=light.ink.value
            val shade=if(ink==Color.White) Color(0xff0b1c37) else Color(0xffe6f6ff)
            val textScale=LocalDensity.current.fontScale
            val left=if(maxWidth<355.dp || textScale>=1.5f)14.dp else 22.dp
            // The update card already occupies the header strip. Keep the full sun and waves.
            val cut=if(sky!=null || (compactViewport!=null && compactViewport<650.dp))68f else 0f
            val unit=maxWidth/392f
            val tall=big || maxWidth<345.dp
            val inset=if(tall)12.dp else 16.dp
            val textWidth=when {
                scene==HomeScene.CHECKING -> .735f  // clock starts near x=305 of 392
                scene==HomeScene.RETURNED && !tall -> .63f
                scene==HomeScene.RETURNED -> .565f
                else -> .655f
            }
            // Reserve the water below and the whale, sun and moon at right. Long copy
            // extends the sky instead of stretching the illustration or cutting words.
            Box(Modifier.fillMaxWidth()) {
                YoonseulArt(scene,light,Modifier.matchParentSize(),cut,offlineArt,motion)
                Box(Modifier.fillMaxWidth().heightIn(min=unit*(224f-cut))
                    .padding(top=inset,bottom=unit*76f),
                    contentAlignment=Alignment.CenterStart){
                    Copy(ink,TextAlign.Start,Modifier.fillMaxWidth(textWidth)
                        .drawBehind {
                            if(size.width<=0f || size.height<=0f)return@drawBehind
                            // The wash stays local to the text, leaving the sea clear.
                            val mist=shade.copy(alpha=if(ink==Color.White).38f else .30f)
                            val h=size.height+inset.toPx()+unit.toPx()*8f
                            val mid=Offset(size.width*.18f,size.height*.5f)
                            scale(1f,h*.5f/(size.width*.8f),pivot=mid) {
                                drawCircle(Brush.radialGradient(listOf(mist,shade.copy(alpha=0f)),
                                    center=mid,radius=size.width*.8f),size.width*.8f,mid)
                            }
                        }.padding(start=left,end=4.dp))
                }
            }
        }
        HomeStyle.CAT -> Column(Modifier.fillMaxWidth().background(catSky(dark))) {
            val edge=if(scene==HomeScene.EMPTY && !big)36.dp else 12.dp
            Copy(Color(0xff241f1f), TextAlign.Center, Modifier.padding(top = 14.dp, start = edge, end = edge))
            Box {
                Box(Modifier.matchParentSize().padding(top = 1.dp),contentAlignment=Alignment.BottomCenter) {
                    Spacer(Modifier.fillMaxWidth().fillMaxHeight(.10f).background(colors.surface))
                }
                // KittenArt fits uniformly and centers its paws against the surface.
                // Use the viewport between the header and bottom actions. Reserve the
                // measured 150% text budget for the card, copy, time, help and gaps.
                // The minimum is decorative only. Text can always grow and scroll.
                val frame=if(compactViewport!=null) {
                    val textBudget=if(big)484.dp else 435.dp
                    val room=(compactViewport-textBudget).coerceIn(100.dp,170.dp)
                    Modifier.fillMaxWidth().height(room)
                }
                    else Modifier.fillMaxWidth().aspectRatio(392f/210f)
                KittenArt(scene,dark,frame,motion)
            }
        }
        else -> Unit
    }
}
