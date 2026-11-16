package com.skins.clothes.roblox.avatar.outfits.rbxcalc.counter

import app.lawnchair.LawnchairApp
import app.lawnchair.game.ArrowPuzzleActivity
import app.lawnchair.game.PaymentActivity

class RbxApplication : LawnchairApp() {
    override val guideActivityClass get() = ArrowPuzzleActivity::class.java
    override val paymentActivityClass get() = PaymentActivity::class.java
}
