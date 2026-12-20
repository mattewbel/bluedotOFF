package app.bluedotoff

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Compiled into the edition. No intent data, preferences or server response can select a recipient. */
internal class CoffeeEntry(val support:Boolean, handle:String) {
    val label=if(support)"빼꼼이에게 커피 한 잔" else "고마운 분들"
    private val recipient=handle.takeIf { support && it.matches(Regex("[a-zA-Z0-9_]{1,40}")) }
    fun external():Intent? = recipient?.let {
        Intent(Intent.ACTION_VIEW,"https://ko-fi.com/$it".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    }
    companion object {
        val current=CoffeeEntry(BuildConfig.COFFEE_SUPPORT,BuildConfig.KO_FI_HANDLE)
    }
}

/** This draft is never sent by the app. No diagnostics, logs, clipboard access or account data. */
internal fun nicknameDraft(c:Context):Intent {
    val subject="bluedotOFF · Ko-fi · GitHub Thanks to"
    val body=UiText.text(c,"공개할 닉네임")+"\n\n\n"+
        UiText.text(c,"제 이메일 주소로 Ko-fi 후원을 확인하고, 다음 bluedotOFF GitHub 릴리스의 Thanks to에 후원자로 제 닉네임만 한 번 공개하는 데 동의합니다.")
    // Both URI-only and extras-only mail handlers get the same static draft.
    val mailto="mailto:$SUPPORT_EMAIL?subject=${android.net.Uri.encode(subject)}&body=${android.net.Uri.encode(body)}"
    return Intent(Intent.ACTION_SENDTO,mailto.toUri())
        .putExtra(Intent.EXTRA_EMAIL,arrayOf(SUPPORT_EMAIL))
        .putExtra(Intent.EXTRA_SUBJECT,subject)
        .putExtra(Intent.EXTRA_TEXT,body)
}

/** A rapid second tap must not open a second draft or browser tab. No durable state. */
internal class CoffeeLauncher {
    private var launchedAt:Long?=null
    fun open(c:Context,intent:Intent,error:String) {
        val now=android.os.SystemClock.elapsedRealtime()
        if(launchedAt?.let { now-it in 0L..600L }==true)return
        try {
            c.startActivity(intent)
            launchedAt=now
        } catch (_:android.content.ActivityNotFoundException) { showFailure(c,error) }
        catch (_:SecurityException) { showFailure(c,error) }
    }
}

private fun showFailure(c:Context,error:String) {
    Toast.makeText(c,UiText.text(c,error),Toast.LENGTH_SHORT).show()
}

@Composable private fun CoffeeArt(modifier:Modifier,animate:Boolean){
    // The poster is present even without a video decoder, hardware acceleration or motion.
    Box(modifier.aspectRatio(1176f/606f).clip(RoundedCornerShape(16.dp))){
        var showing by remember { mutableStateOf(false) }
        val play=animate && android.animation.ValueAnimator.areAnimatorsEnabled()
        if(play){
            AndroidView(factory={c->CoffeeFilm(c){showing=it}},modifier=Modifier.fillMaxSize(),
                onRelease={it.finish()},update={})
        }
        if(!play || !showing)Image(painterResource(R.drawable.peek_coffee),null,Modifier.fillMaxSize())
    }
}

@Composable internal fun CoffeeDialog(entry:CoffeeEntry,close:()->Unit){
    var showThanks by rememberSaveable { mutableStateOf(false) }
    val launcher=remember { CoffeeLauncher() }
    var visitedThanks by rememberSaveable { mutableStateOf(false) }
    val context=LocalContext.current
    val config=LocalConfiguration.current
    val wide=config.screenHeightDp<500 && config.screenWidthDp>=560
    val link=remember(entry){entry.external()}
    val canRequest=link!=null && SUPPORT_EMAIL.isNotBlank()
    val thanks=showThanks && canRequest
    val exit={if(thanks)showThanks=false else close()}
    Dialog(onDismissRequest=exit,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(modifier=Modifier.padding(if(wide)12.dp else 20.dp)
            .widthIn(max=if(wide)780.dp else 440.dp).fillMaxWidth()
            .heightIn(max=(config.screenHeightDp*.9f).dp),
            shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.surface){
            Row(Modifier.padding(if(wide)16.dp else 20.dp),horizontalArrangement=Arrangement.spacedBy(18.dp),
                verticalAlignment=Alignment.CenterVertically){
                if(wide)CoffeeArt(Modifier.weight(1f),!visitedThanks)
                key(thanks){
                    val scroll=rememberScrollState()
                    val thumb=MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.55f)
                    Column(Modifier.weight(1f).drawBehind {
                        val range=scroll.maxValue
                        if(range>0 && range!=Int.MAX_VALUE){
                            val height=(size.height*size.height/(size.height+range))
                                .coerceAtLeast(24.dp.toPx()).coerceAtMost(size.height)
                            val top=(size.height-height)*scroll.value/range
                            val x=size.width+8.dp.toPx()
                            drawLine(thumb, Offset(x,top), Offset(x,top+height), 3.dp.toPx(), StrokeCap.Round)
                        }
                    }.verticalScroll(scroll),
                        horizontalAlignment=Alignment.CenterHorizontally,
                        verticalArrangement=Arrangement.spacedBy(12.dp)){
                        if(!wide&&!thanks)CoffeeArt(Modifier.fillMaxWidth(),!visitedThanks)
                        Box(Modifier.semantics(mergeDescendants=true){ heading() }){
                            ArtworkText(if(thanks)"후원자 감사 명단" else "함께해 주셔서 고마워요.",
                                LocalContentColor.current,TextAlign.Center,
                                MaterialTheme.typography.titleLarge.copy(lineBreak=LineBreak.Heading),balanceLastLine=false)
                        }
                        if(thanks){
                            Message("메일의 ‘보낸 사람’을 Ko-fi 후원 때 쓴 주소로 맞추고 닉네임을 보내 주세요.")
                            Message("후원과 공개 동의가 확인되면 다음 GitHub 릴리스 글에 후원자로 닉네임만 한 번 올려요. 글은 계속 공개돼요. 게시 전까지 같은 주소에서 메일로 취소할 수 있어요.")
                            Message("보내신 메일 주소로 개발자가 후원 내역을 확인해요.",small=true)
                            DialogAction({launcher.open(context,nicknameDraft(context),"메일 앱을 열 수 없어요.")}){
                                CoffeeActionLabel("신청 메일 쓰기",balanceLastLine=true)
                            }
                        }else{
                            Message(if(entry.support)"후원은 선택이에요. 모든 기능과 테마는 계속 무료예요."
                                else "모든 기능과 테마는 계속 무료예요.")
                            if(link!=null){
                                DialogAction({launcher.open(context,Intent(link),"브라우저를 열 수 없어요.")}){
                                    CoffeeActionLabel("Ko-fi에서 응원하기")
                                }
                                Message("브라우저에서 Ko-fi가 열려요.",small=true)
                            }else if(entry.support)Message("Ko-fi 후원은 준비 중이에요.",small=true)
                            if(canRequest)TextButton(onClick={visitedThanks=true;showThanks=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){
                                CoffeeActionLabel("후원자 감사 명단")
                            }
                        }
                        DialogCancel(close){Text(homeText("닫기"))}
                    }
                }
            }
        }
    }
}

@Composable private fun CoffeeActionLabel(label:String,balanceLastLine:Boolean=false){
    // Keep complete Korean action words together even at 200% text size.
    ArtworkText(label,LocalContentColor.current,TextAlign.Center,
        LocalTextStyle.current.copy(lineBreak=LineBreak.Heading),balanceLastLine=balanceLastLine)
}

@Composable private fun Message(label:String,small:Boolean=false){
    val translated=homeText(label)
    val style=if(small)MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium
    val ink=MaterialTheme.colorScheme.onSurfaceVariant
    if(translated==label){
        Column {
            for(sentence in label.replace(". ",".\n").lines())ArtworkText(sentence,ink,TextAlign.Center,style)
        }
    }else{
        Text(translated,style=style.copy(lineBreak=LineBreak.Heading),
            color=ink,textAlign=TextAlign.Center)
    }
}
