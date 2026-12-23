package app.bluedotoff

import android.app.Application
import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[34],application=Application::class,qualifiers="ko-rKR-mdpi")
class WidgetThemeTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val watching=StatusWidget.State(true,0L,12,0,0)
    private fun saveTheme(theme:HomeStyle) {
        app.getSharedPreferences(HolidayIcon.PREFERENCES,0).edit().putString("home",theme.id).apply()
    }
    private fun draw(s:StatusWidget.State,w:Int,h:Int,existing:View?=null):View{
        val remote=StatusWidget.views(app,s,h,w)
        val root=if(existing==null)remote.apply(app,FrameLayout(app)) else existing.also{remote.reapply(app,it)}
        fun px(dp:Int)=(dp*app.resources.displayMetrics.density+.5f).toInt()
        root.measure(View.MeasureSpec.makeMeasureSpec(px(w),View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(px(h),View.MeasureSpec.EXACTLY))
        root.layout(0,0,px(w),px(h))
        return root
    }
    private fun picture(name:String,root:View){
        val dir=File(checkNotNull(System.getProperty("screenshotDir")));dir.mkdirs()
        val bmp=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir,"121-$name.png").outputStream().use{check(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}
        bmp.recycle()
    }
    private fun views(day:String){
        val at=java.time.ZonedDateTime.of(2026,12,18,8,5,0,0,java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        for(theme in HomeStyle.entries){
            saveTheme(theme)
            val live=watching.copy(checkedAt=at)
            for((tag,s) in listOf("normal" to live,"attention" to live.copy(reapply=3),
                "progress" to live.copy(refreshing=true),"off" to live.copy(watching=false),
                "done" to live.copy(completed=2),"manual" to live.copy(watching=false,wireless=true))){
                val root=draw(s,330,72)
                val icon=root.findViewById<ImageView>(R.id.widget_refresh)
                if(s.watching||s.wireless){
                    assertNotNull(icon.drawable)
                    assertEquals("확인 및 재적용",icon.contentDescription)
                    assertEquals(View.VISIBLE,icon.visibility)
                }else assertEquals(View.GONE,icon.visibility)
                picture("$day-${theme.id}-$tag",root)
            }
        }
    }
    @Test @Config(qualifiers="ko-rKR-xxhdpi") fun light()=views("light")
    @Test @Config(qualifiers="ko-rKR-night-xxhdpi") fun dark()=views("dark")
    private fun View.shown(id:Int)=findViewById<View>(id).visibility==View.VISIBLE
    @Test fun allThemesReapplyInPlaceAndRetainSeparateClickTargets(){
        var previous:View?=null
        for(theme in HomeStyle.entries + HomeStyle.CLASSIC){
            saveTheme(theme)
            val root=draw(watching.copy(reapply=2),330,72,previous)
            previous=root
            val classic=theme==HomeStyle.CLASSIC
            assertEquals(classic,root.shown(R.id.widget_dot))
            assertEquals(!classic,root.shown(R.id.widget_art))
            assertFalse(root.shown(R.id.widget_mini))
            assertEquals("다시 적용할 앱 2개",root.findViewById<TextView>(R.id.widget_title).text)
            assertTrue(root.performClick())
            assertEquals("app.bluedotoff.REAPPLY",shadowOf(app).nextStartedActivity.action)
            assertTrue(root.findViewById<View>(R.id.widget_refresh).performClick())
            assertEquals(WidgetRefreshReceiver::class.java.name,shadowOf(app).broadcastIntents.last().component?.className)
            draw(watching.copy(watching=false),180,56,root)
            assertFalse(root.shown(R.id.widget_refresh))
            assertEquals(!classic,root.shown(R.id.widget_mini))
            assertFalse(root.shown(R.id.widget_art))
            assertEquals("감시 꺼짐",root.findViewById<TextView>(R.id.widget_title).text)
        }
    }

    @Test fun choosingThemeRedrawsTwoPlacedWidgetsWithoutStartingRefresh(){
        val manager=app.getSystemService(AppWidgetManager::class.java)
        val host=shadowOf(manager)
        val ids=host.createWidgets(StatusWidgetReceiver::class.java,R.layout.widget_status,2)
        for((index,id) in ids.withIndex()){
            manager.updateAppWidgetOptions(id,Bundle().apply{
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,330)
                if(index==1)putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES,
                    arrayListOf(android.util.SizeF(360f,90f),android.util.SizeF(180f,72f)))
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,72)
            })
        }
        val executor=StatusWidget::class.java.getDeclaredField("worker").apply{isAccessible=true}.get(StatusWidget) as ExecutorService
        fun drain(){executor.submit{}.get(5,TimeUnit.SECONDS)}
        drain()
        val before=StatusWidget.state(app,false)
        val appearance=Appearance(app)
        for(theme in listOf(HomeStyle.CAT,HomeStyle.SEA,HomeStyle.YARD,HomeStyle.STATUS,HomeStyle.CLASSIC)){
            appearance.choose(theme)
            drain()
            for((index,id) in ids.withIndex()){
                val root=host.getViewFor(id)
                val art=root.findViewById<ImageView>(if(index==0)R.id.widget_art else R.id.widget_mini)
                assertEquals(theme!=HomeStyle.CLASSIC,art.visibility==View.VISIBLE)
                if(theme!=HomeStyle.CLASSIC)assertEquals(when(theme){
                    HomeStyle.CAT->R.drawable.widget_cat
                    HomeStyle.SEA->R.drawable.widget_sea
                    HomeStyle.YARD->R.drawable.widget_yard
                    else->R.drawable.widget_muted
                },shadowOf(art.drawable).createdFromResId)
            }
            assertEquals(before,StatusWidget.state(app,false))
        }
    }

    @Test fun yardWarningAndResizeReuseTheCorrectArtwork(){
        saveTheme(HomeStyle.YARD)
        val root=draw(watching,330,72)
        fun art(id:Int)=shadowOf(root.findViewById<ImageView>(id).drawable).createdFromResId
        assertEquals(R.drawable.widget_yard,art(R.id.widget_art))
        draw(watching.copy(reapply=2),180,56,root)
        assertTrue(root.shown(R.id.widget_mini))
        assertEquals(R.drawable.widget_yard_alert,art(R.id.widget_mini))
        draw(watching.copy(notice="test cleanup"),330,72,root)
        assertEquals(R.drawable.widget_yard_alert,art(R.id.widget_art))
        draw(watching.copy(watching=false),330,72,root)
        assertEquals(R.drawable.widget_yard,art(R.id.widget_art))
        assertFalse(root.shown(R.id.widget_refresh))
        saveTheme(HomeStyle.CLASSIC)
        draw(watching,330,72,root)
        assertTrue(root.shown(R.id.widget_dot))
        assertFalse(root.shown(R.id.widget_art))
    }
    @Test @Config(sdk=[30]) fun compactLabelsRetainTheMeaningAndResetOnResize(){
        for(theme in HomeStyle.entries){
            saveTheme(theme)
            val attention=watching.copy(reapply=3)
            val root=draw(attention,180,56)
            val title=root.findViewById<TextView>(R.id.widget_title)
            assertEquals("재적용 · 3",title.text)
            assertEquals("다시 적용할 앱 3개",title.contentDescription)
            assertEquals(0,title.layout.getEllipsisCount(0))
            draw(watching.copy(check=2),180,56,root)
            assertEquals("앱 확인",title.text)
            assertEquals("직접 확인할 앱 2개",title.contentDescription)
            draw(watching.copy(watching=false,unconfirmed=true),180,56,root)
            assertEquals("확인 필요",title.text)
            assertNull(title.contentDescription)
            draw(watching.copy(check=1),330,72,root)
            assertNull(title.contentDescription)
            assertEquals("직접 확인할 앱 1개",title.text)
            draw(watching.copy(notice="test cleanup"),180,56,root)
            assertEquals("test cleanup",root.findViewById<TextView>(R.id.widget_status).text)
            draw(watching.copy(notice="test cleanup",watching=false),180,56,root)
            assertEquals("무선 디버깅 끄기",title.text)
            assertFalse(root.shown(R.id.widget_refresh))
        }
    }

    @Test @Config(sdk=[35],qualifiers="en-rUS-night-mdpi") fun iconLabelAndOldLayoutReplacement(){
        val host=FrameLayout(app)
        for(theme in HomeStyle.entries){
            saveTheme(theme)
            val live=StatusWidget.views(app,watching,72,330)
            assertNotEquals(R.layout.widget_status,live.layoutId)
            val root=live.apply(app,host)
            val action=root.findViewById<ImageView>(R.id.widget_refresh)
            assertEquals("Check and reapply",action.contentDescription)
            assertEquals(R.drawable.widget_refresh,shadowOf(action.drawable).createdFromResId)
        }
    }

    @Test fun repeatedMeasureAndResizeRestoreRegularTitleSize(){
        saveTheme(HomeStyle.SEA)
        val tiny=watching.copy(reapply=999999)
        val root=draw(tiny,180,56)
        val title=root.findViewById<TextView>(R.id.widget_title)
        repeat(3){root.requestLayout();draw(tiny,180,56,root)}
        val narrow=title.textSize
        repeat(3){root.requestLayout();draw(watching,330,72,root)}
        assertEquals("narrow was $narrow",16f,title.textSize,.1f)
        assertEquals("12개 앱 숨김 유지",title.text)
        assertNull(title.contentDescription)
    }

    @Test fun cleanupOnSecondLineLeavesRoomForTheAction(){
        saveTheme(HomeStyle.CAT)
        val root=draw(watching.copy(reapply=3,notice="test cleanup"),180,72)
        val title=root.findViewById<TextView>(R.id.widget_title)
        assertEquals("test cleanup",root.findViewById<TextView>(R.id.widget_status).text)
        assertEquals("재적용 · 3",title.text)
        assertEquals("다시 적용할 앱 3개",title.contentDescription)
        assertEquals(0,title.layout.getEllipsisCount(0))
    }

    @Test fun launcherChoosesEachSizeIndependently(){
        val narrow=android.util.SizeF(180f,48f)
        val wide=android.util.SizeF(330f,90f)
        fun remote(sizes:List<android.util.SizeF>)=StatusWidget.widgetViews(app,watching.copy(reapply=3),
            Bundle().apply{
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,330)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,90)
                putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES,ArrayList(sizes))
            },HomeStyle.SEA)
        val all=remote(listOf(narrow,wide,narrow))
        // Call the framework's launcher-side selector in Robolectric only.
        val select=android.widget.RemoteViews::class.java.getMethod("getRemoteViewsToApply",
            android.content.Context::class.java,android.util.SizeF::class.java)
        fun choose(size:android.util.SizeF)=select.invoke(all,app,size) as android.widget.RemoteViews
        val root=choose(narrow).apply(app,FrameLayout(app))
        val title=root.findViewById<TextView>(R.id.widget_title)
        assertTrue(root.shown(R.id.widget_mini))
        assertFalse(root.shown(R.id.widget_status))
        assertEquals("재적용 · 3",title.text)
        choose(wide).reapply(app,root)
        assertTrue(root.shown(R.id.widget_art))
        assertTrue(root.shown(R.id.widget_status))
        assertEquals("다시 적용할 앱 3개",title.text)
        choose(narrow).reapply(app,root)
        assertTrue(root.shown(R.id.widget_mini))
        assertFalse(root.shown(R.id.widget_art))
        for(sizes in listOf(listOf(android.util.SizeF(0f,0f)),(1..17).map{android.util.SizeF(180f+it,60f)})){
            remote(sizes).reapply(app,root)
            assertTrue(root.shown(R.id.widget_art))
        }
    }

    @Test @Config(qualifiers="de-rDE-mdpi") fun longTranslationKeepsTheCount(){
        saveTheme(HomeStyle.CAT)
        val root=draw(watching.copy(reapply=3),330,72)
        val title=root.findViewById<TextView>(R.id.widget_title)
        assertEquals(0,title.layout.getEllipsisCount(0))
        assertTrue(title.text.endsWith("3"))
        assertEquals(UiText.text(app,"다시 적용할 앱 3개"),title.contentDescription)
        draw(watching.copy(reapply=3),500,72,root)
        assertNull(title.contentDescription)
        assertEquals(UiText.text(app,"다시 적용할 앱 3개"),title.text)
    }

    @Test fun unknownThemeUsesClassic(){
        app.getSharedPreferences(HolidayIcon.PREFERENCES,0).edit().putString("home","unknown").apply()
        assertTrue(draw(watching,330,72).shown(R.id.widget_dot))
    }

    @Test fun sizesAndFontScales(){
        for(scale in listOf(1f,1.5f,2f)){
            RuntimeEnvironment.setFontScale(scale)
            for(theme in HomeStyle.entries){
                saveTheme(theme)
                for(w in listOf(180,250,330))for(h in listOf(56,72,110)){
                    val root=draw(watching.copy(reapply=3),w,h)
                    val icon=root.findViewById<ImageView>(R.id.widget_refresh)
                    assertEquals(48,icon.width);assertEquals(48,icon.height)
                    if(w==180 && scale==2f){
                        val title=root.findViewById<TextView>(R.id.widget_title)
                        assertEquals("재적용",title.text)
                        assertEquals("다시 적용할 앱 3개",title.contentDescription)
                        assertEquals(0,title.layout.getEllipsisCount(0))
                    }
                    for(id in listOf(R.id.widget_title,R.id.widget_status)){
                        val v=root.findViewById<TextView>(id)
                        if(!root.shown(id))continue
                        assertTrue(v.width>0 && v.height>=v.lineHeight)
                        assertTrue(v.left+(v.parent as View).left+v.width<=icon.left)
                    }
                    if(theme==HomeStyle.SEA || h==56&&w==180)
                        picture("size-${theme.id}-$w-$h-$scale",root)
                }
            }
        }
    }
}
