package app.bluedotoff

import android.content.Context
import android.net.*
import android.os.Handler
import android.os.Looper

/** Home only. A VPN can report WIFI for a while after the actual Wi-Fi network disappears. */
internal object HomeWifiObserver {
    enum class Change { LOST, READY, REPLACED }

    class State<K>(initial:Set<K>, private val emit:(Change)->Unit) {
        private class Facts(var usable:Boolean=false,var linked:Boolean=false)
        private val active=initial.associateWith { Facts(true,true) }.toMutableMap()
        private val provisional=initial.toMutableSet()
        // Remember the cohort that justified the last check, not the union of all networks seen.
        private var anchor=initial.toSet()

        fun available(n:K){
            provisional.remove(n)
            active.getOrPut(n){ Facts() }
        }
        fun lost(n:K){
            provisional.remove(n)
            if(active.remove(n)!=null)compare()
        }
        fun capabilities(n:K,usable:Boolean){
            val facts=active[n]?:return
            if(facts.usable==usable)return
            facts.usable=usable
            compare()
        }
        fun link(n:K,linked:Boolean){
            val facts=active[n]?:return
            if(facts.linked==linked)return
            facts.linked=linked
            compare()
        }
        // A network lost between the initial snapshot and registration gets no onLost.
        // Never resurrect a lost network or overwrite a callback with a synchronous getter.
        fun reconcile(snapshot:()->Set<K>?){
            if(provisional.isEmpty())return
            val stillPresent=snapshot()?:return
            active.keys.removeAll(provisional-stillPresent)
            provisional.clear()
            compare()
        }
        private fun compare(){
            val now=active.filterValues { it.usable && it.linked }.keys
            val change=when {
                now.isEmpty() && anchor.isNotEmpty()->Change.LOST
                now.isEmpty()->return
                anchor.isEmpty()->Change.READY
                anchor.any { it in now }->return
                else->Change.REPLACED
            }
            anchor=now
            emit(change)
        }
    }

    private val request by lazy {
        NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
    }
    private fun usable(caps:NetworkCapabilities,observedOnly:Boolean=true)=
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        (!observedOnly || request.canBeSatisfiedBy(caps)) &&
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)

    // A VPN is never sufficient evidence for a direct Home connection. Keep the existing
    // independent getter as a second check when a link returns before its properties settle.
    @Suppress("DEPRECATION")
    fun connected(context:Context,observedOnly:Boolean=true):Boolean=runCatching {
        val manager=context.getSystemService(ConnectivityManager::class.java)
        manager.allNetworks.any { n->
            manager.getNetworkCapabilities(n)?.let{usable(it,observedOnly)}==true &&
                manager.getLinkProperties(n)?.interfaceName!=null
        }
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    fun singleLink(context:Context):Network?=runCatching {
        val manager=context.getSystemService(ConnectivityManager::class.java)
        manager.allNetworks.singleOrNull { n->
            manager.getNetworkCapabilities(n)?.let{usable(it)}==true &&
                manager.getLinkProperties(n)?.interfaceName!=null
        }
    }.getOrNull()

    fun observe(context:Context,changed:(Change)->Unit):AutoCloseable {
        val manager=context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        fun snapshot()=runCatching {
            manager.allNetworks.filterTo(mutableSetOf()) { n->
                val caps=manager.getNetworkCapabilities(n)?:return@filterTo false
                usable(caps) &&
                    manager.getLinkProperties(n)?.interfaceName!=null
            }
        }.getOrNull()
        val state=State(snapshot().orEmpty(),changed)
        // Serialize with lifecycle and discovery. No network getters or app actions in a callback.
        val main=Handler(Looper.getMainLooper())
        var closed=false
        fun submit(action:()->Unit){ main.post { if(!closed)action() } }
        val callback=object:ConnectivityManager.NetworkCallback(){
            override fun onAvailable(network:Network)=submit { state.available(network) }
            override fun onLost(network:Network)=submit { state.lost(network) }
            override fun onCapabilitiesChanged(network:Network,networkCapabilities:NetworkCapabilities){
                val ready=usable(networkCapabilities)
                submit { state.capabilities(network,ready) }
            }
            override fun onLinkPropertiesChanged(network:Network,linkProperties:LinkProperties){
                val linked=linkProperties.interfaceName!=null
                submit { state.link(network,linked) }
            }
        }
        manager.registerNetworkCallback(request,callback)
        main.postDelayed({ if(!closed)state.reconcile(::snapshot) },500L)
        return AutoCloseable {
            closed=true
            main.removeCallbacksAndMessages(null)
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }
}
