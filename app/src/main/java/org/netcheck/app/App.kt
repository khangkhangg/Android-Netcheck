package org.netcheck.app

import android.app.Application
import org.netcheck.app.calls.CallsImpl
import org.netcheck.app.core.Graph
import org.netcheck.app.data.PolicyImpl
import org.netcheck.app.data.SettingsImpl
import org.netcheck.app.data.StoreImpl
import org.netcheck.app.engine.EngineImpl
import org.netcheck.app.hotspot.Hotspot
import org.netcheck.app.lists.ListsImpl
import org.netcheck.app.scan.ScannerImpl

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Graph.settings = SettingsImpl(this)
        Graph.lists = ListsImpl()
        Graph.store = StoreImpl(this)
        Graph.policy = PolicyImpl(this)
        Graph.engine = EngineImpl()
        Graph.scanner = ScannerImpl()
        Graph.calls = CallsImpl()
        Graph.lists.start(this)
        Graph.scanner.start(this)
        Graph.calls.start(this)
        Hotspot.start(this)
    }
}
