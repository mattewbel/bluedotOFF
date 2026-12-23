package app.bluedotoff

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.time.ZonedDateTime

/** One calendar observation for Home and its theme previews. */
internal val LocalFestive = compositionLocalOf { false }

/** Only the in-app artwork changes. Refresh when resumed and at local midnight. */
@Composable internal fun rememberHolidayHome():Boolean {
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var festive by remember { mutableStateOf(HolidayIcon.inAppToday()) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while(true) {
                festive=HolidayIcon.inAppToday()
                val now=ZonedDateTime.now()
                val midnight=now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                delay((midnight.toInstant().toEpochMilli()-now.toInstant().toEpochMilli()).coerceAtLeast(1000))
            }
        }
    }
    return festive
}

/** Same artwork as the existing Christmas launcher icon, shown within the app. */
@Composable internal fun HolidayMark(modifier:Modifier) {
    val ctx=LocalContext.current
    val img=remember(ctx){requireNotNull(ctx.getDrawable(R.mipmap.ic_launcher_christmas)).toBitmap(132,132).asImageBitmap()}
    Image(img,null,modifier.graphicsLayer{scaleX=1.28f;scaleY=1.28f}.clip(CircleShape))
}

@Composable internal fun WinterLights(modifier:Modifier,cat:Boolean=false) {
    Canvas(modifier) {
        val u=size.width/390f
        val snow=Color.White
        val marks=listOf(278 to 20,305 to 6,369 to 13,253 to 53,377 to 60,308 to 83,271 to 75,357 to 90,239 to 15,286 to 45,347 to 37,383 to 25,318 to 67)
        for((i,p) in marks.withIndex()){
            val x=p.first*u
            val y=p.second*u*(if(cat).73f else 1f)
            if(cat && (i%3==0 || p.first>=335 && p.second>28) || !cat && i==0)continue
            if(cat&&i%2==0 || !cat && i%4==0){
                val r=(if(cat)5.5f else 4f)*u
                for(a in 0 until 6){
                    val ang=a*Math.PI/3+Math.PI/6
                    val d=Offset(kotlin.math.cos(ang).toFloat()*r,kotlin.math.sin(ang).toFloat()*r)
                    drawLine(snow,Offset(x,y),Offset(x,y)+d,1.45f*u,StrokeCap.Round)
                    if(cat)drawLine(snow,Offset(size.width-x,y),Offset(size.width-x,y)+d,1.45f*u,StrokeCap.Round)
                }
            }else{
                drawCircle(snow.copy(alpha=.90f),u*(1.1f+i%3*.55f),Offset(x,y))
                if(cat)drawCircle(snow,u*1.7f,Offset(size.width-x,y))
            }
        }
    }
}
