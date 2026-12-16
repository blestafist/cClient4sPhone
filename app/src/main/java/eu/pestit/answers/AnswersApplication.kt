package eu.pestit.answers

import android.app.Application
import eu.pestit.answers.controller.AnswersController

class AnswersApplication : Application() {

    lateinit var controller: AnswersController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = AnswersController(this)
        controller.start()
    }
}
