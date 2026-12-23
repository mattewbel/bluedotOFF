package app.bluedotoff

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.bluedotoff.adb.AutoBlocker
import app.bluedotoff.core.SetupFlow

/** Presentation only. Never ask for a different transport when a helper can already read. */
internal enum class HomeConnection { NONE, WIFI, PC, SHIZUKU, SETUP, RETRY, DEBUGGING }
internal fun UiModel.homeConnection():HomeConnection {
    if(gate!=Gate.READY || journalProblem || watchRunning || busy || watchStarting ||
        rechecking || readRetrying || checkingRegistered || pairingExpired ||
        compatibility==SetupFlow.OS_CHANGED || AutoBlocker.isGuide(compatibility) && wifiConnected)
        return HomeConnection.NONE
    // A stopped watch has its own USB, PC and Shizuku recovery controls.
    if(backgroundWatch && (!watchDebuggingReady || pcOnly || shizuku))return HomeConnection.NONE
    if(shizuku)return when {
        connected -> HomeConnection.NONE
        shizukuInstalled -> HomeConnection.SHIZUKU
        else -> HomeConnection.SETUP
    }
    if(pcOnly)return if(connected)HomeConnection.NONE else HomeConnection.PC
    if(compatibility=="개발자 옵션을 켜주세요." && !connected)return HomeConnection.SETUP
    if(connected)return HomeConnection.NONE
    if(!wifiConnected && paired && scopeResolved && !scopePending && !scopePreview &&
        (autoManagement && autoPermission || wirelessDebugging) &&
        visibleEntries.any{it.enabled})return HomeConnection.WIFI
    if(automaticReady)return if(lastCheckFailed)HomeConnection.RETRY else HomeConnection.NONE
    if(wifiConnected && paired && !wirelessDebugging && !autoManagement &&
        compatibility=="무선 디버깅을 켜주세요.")return HomeConnection.DEBUGGING
    return HomeConnection.SETUP
}

internal val HomeActionHeight=52.dp
internal val HomeActionShape=RoundedCornerShape(15.dp)

@Composable internal fun HomeClassicAction(text:String,click:()->Unit,enabled:Boolean,primary:Boolean=false) {
    val size=Modifier.fillMaxWidth().heightIn(min=HomeActionHeight)
    val shape=RoundedCornerShape(BlueDotAppearance.BUTTON_RADIUS.dp)
    if(primary) Button(onClick=click,enabled=enabled,modifier=size,shape=shape){
        Text(homeText(text),style=MaterialTheme.typography.titleSmall)
    }else OutlinedButton(onClick=click,enabled=enabled,modifier=size,shape=shape){
        Text(homeText(text),style=MaterialTheme.typography.titleSmall)
    }
}

@Composable internal fun HomeReconnectButton(style:HomeStyle,label:String,wifi:Boolean,enabled:Boolean,click:()->Unit) {
    val illustrated=style!=HomeStyle.STATUS
    Button(onClick=click,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=HomeActionHeight),
        contentPadding=PaddingValues(horizontal=10.dp,vertical=10.dp),shape=HomeActionShape){
        if(wifi){
            val ink=LocalContentColor.current
            Canvas(Modifier.size(20.dp)){
                val u=size.width/24f
                for(r in listOf(14f,9.5f,5f))
                    drawArc(ink,225f,90f,false,Offset((12-r)*u,(19.5f-r)*u),Size(2*r*u,2*r*u),
                        style=Stroke(1.95f*u,cap=StrokeCap.Round))
                drawCircle(ink,1.45f*u,Offset(12*u,19.5f*u))
            }
            Spacer(Modifier.width(6.dp))
        }
        Text(homeText(label),style=if(illustrated)MaterialTheme.typography.titleMedium.copy(fontWeight=FontWeight.Bold)
            else MaterialTheme.typography.titleSmall)
    }
}
