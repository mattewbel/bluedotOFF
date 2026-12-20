package app.bluedotoff

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner

/** Single silent, local 5s clip. Keep the poster until Android reports the first frame. */
internal class CoffeeFilm(context:Context,private val showVideo:(Boolean)->Unit={}):TextureView(context),TextureView.SurfaceTextureListener {
    private var player:MediaPlayer?=null
    private var output:Surface?=null
    private var lifecycle:Lifecycle?=null
    private var finished=false
    private val observer=LifecycleEventObserver { _, event ->
        if(event==Lifecycle.Event.ON_RESUME && isAvailable)surfaceTexture?.let(::playIfReady)
        if(event==Lifecycle.Event.ON_PAUSE || event==Lifecycle.Event.ON_DESTROY)finish()
    }

    init {
        isOpaque=false
        importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
        surfaceTextureListener=this
    }

    override fun onAttachedToWindow(){
        super.onAttachedToWindow()
        if(finished)return
        val owner=findViewTreeLifecycleOwner()
        if(owner==null || !isHardwareAccelerated){finish();return}
        lifecycle=owner.lifecycle
        owner.lifecycle.addObserver(observer)
    }

    override fun onSurfaceTextureAvailable(texture:SurfaceTexture,w:Int,h:Int)=playIfReady(texture)

    private fun playIfReady(texture:SurfaceTexture){
        if(finished || player!=null || lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED)!=true)return
        try{
            val surface=Surface(texture)
            output=surface
            val p=MediaPlayer()
            player=p
            p.setSurface(surface)
            resources.openRawResourceFd(R.raw.peek_coffee).use {
                p.setDataSource(it.fileDescriptor,it.startOffset,it.length)
            }
            p.setOnPreparedListener { ready ->
                if(player===ready && !finished)try { ready.start() } catch (_:RuntimeException){ finish() }
            }
            p.setOnInfoListener { active,what,_ ->
                if(active===player && !finished && what==MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START){
                    showVideo(true)
                }
                false
            }
            p.setOnCompletionListener { finish() }
            p.setOnErrorListener { _,_,_ -> finish();true }
            p.prepareAsync()
        }catch (_:Exception){finish()}
    }

    fun finish(){
        if(finished)return
        finished=true
        lifecycle?.removeObserver(observer)
        lifecycle=null
        val p=player
        player=null
        val surface=output
        output=null
        try { p?.release() } catch (_:RuntimeException) {}
        try { surface?.release() } catch (_:RuntimeException) {}
        alpha=0f
        visibility=GONE
        showVideo(false)
    }

    override fun onSurfaceTextureDestroyed(texture:SurfaceTexture):Boolean { finish();return true }
    override fun onSurfaceTextureSizeChanged(texture:SurfaceTexture,w:Int,h:Int)=Unit
    override fun onSurfaceTextureUpdated(texture:SurfaceTexture)=Unit
    override fun onDetachedFromWindow(){
        finish()
        super.onDetachedFromWindow()
    }
}
