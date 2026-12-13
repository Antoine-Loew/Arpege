package fr.bgtube

import android.app.Application
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        NewPipe.init(OkDownloader.instance, Localization("fr", "FR"), ContentCountry("FR"))
        Library.init(this)
    }
}
