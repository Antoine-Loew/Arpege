package fr.bgtube

import android.app.Application
import android.content.Context
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

class App : Application() {
    companion object {
        lateinit var ctx: Context
            private set
    }

    override fun onCreate() {
        super.onCreate()
        ctx = applicationContext
        Diag.init(this)
        NewPipe.init(OkDownloader.instance, Localization("fr", "FR"), ContentCountry("FR"))
        Library.init(this)
    }
}
