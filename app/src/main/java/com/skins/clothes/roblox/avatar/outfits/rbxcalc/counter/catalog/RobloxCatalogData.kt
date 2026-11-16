package com.skins.clothes.roblox.avatar.outfits.rbxcalc.counter.catalog

import com.skins.clothes.roblox.avatar.outfits.rbxcalc.counter.R

data class RobloxSkinItem(
    val id: String,
    val title: String,
    val category: String,
    val subcategory: String,
    val assetId: String,
    val drawableRes: Int,
    val description: String,
    val tags: List<String> = emptyList()
)

data class RobloxCategory(
    val key: String,
    val title: String,
    val iconRes: Int,
    val itemCount: Int
)

data class ConverterItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val iconRes: Int,
    val ratePerDay: Int,
    val description: String
)

object RobloxCatalogData {

    val categories = listOf(
        RobloxCategory("all", "All Items", R.drawable.ic_outfit, 240),
        RobloxCategory("shirts", "Classic Shirts", R.drawable.ic_shirt, 30),
        RobloxCategory("pants", "Pants & Jeans", R.drawable.ic_pant, 30),
        RobloxCategory("hair", "Cool Hair", R.drawable.ic_hair, 30),
        RobloxCategory("head", "Hats & Heads", R.drawable.ic_head, 41),
        RobloxCategory("accessories", "Wings & Gear", R.drawable.ic_back_, 30),
        RobloxCategory("emotes", "Emote Dances", R.drawable.ic_emotes, 30),
        RobloxCategory("faces", "Expressions", R.drawable.ic_face, 60)
    )

    val converterItems = listOf(
        ConverterItem(
            id = "bc",
            title = "Builders Club to RBX",
            subtitle = "Daily 15 RBX club conversion calculator",
            iconRes = R.drawable.ic_bc_torbx,
            ratePerDay = 15,
            description = "Calculate daily Robux earnings for standard Builders Club membership."
        ),
        ConverterItem(
            id = "tbc",
            title = "Turbo Builders Club (TBC)",
            subtitle = "Daily 35 RBX turbo club calculation",
            iconRes = R.drawable.ic_tbc_to_rbx,
            ratePerDay = 35,
            description = "Estimate cumulative Robux returns for Turbo Builders Club members."
        ),
        ConverterItem(
            id = "obc",
            title = "Outrageous Builders Club (OBC)",
            subtitle = "Daily 60 RBX top-tier calculation",
            iconRes = R.drawable.ic_onc_torbx,
            ratePerDay = 60,
            description = "High-tier calculation for Outrageous Builders Club daily allowance."
        ),
        ConverterItem(
            id = "daily",
            title = "Daily Robux Counter",
            subtitle = "Custom formula counter & reward tracker",
            iconRes = R.drawable.ic_daily,
            ratePerDay = 25,
            description = "Input any number of active gaming days to compute your estimated Robux value."
        )
    )

    val allSkins = listOf(
        // Shirts
        RobloxSkinItem("s1", "Cyber Neon Hoodie", "Shirts", "Classic Wear", "144075659", R.drawable.shirt_img_1, "Futuristic neon trim hoodie with dark aesthetic accents. Ideal for cyber and night city roleplay.", listOf("Neon", "Cyber", "Hoodie")),
        RobloxSkinItem("s2", "Galaxy Starfall Jacket", "Shirts", "Classic Wear", "289104523", R.drawable.shirt_img_2, "Vibrant cosmic galaxy print with deep purple and nebula gradients across both sleeves.", listOf("Galaxy", "Space", "Anime")),
        RobloxSkinItem("s3", "Shadow Ninja Wrap", "Shirts", "Classic Wear", "381920441", R.drawable.shirt_img_3, "Dark shinobi assassin gi with stealth bindings and twin back sheath straps.", listOf("Ninja", "Dark", "Stealth")),
        RobloxSkinItem("s4", "Pastel Oversized Knit", "Shirts", "Classic Wear", "492019384", R.drawable.shirt_img_4, "Cozy aesthetic oversized pastel sweater with ribbed collar and wrist cuffs.", listOf("Pastel", "Cute", "Cozy")),
        RobloxSkinItem("s5", "Retro Streetwear Tee", "Shirts", "Classic Wear", "510293847", R.drawable.shirt_img_5, "90s vintage boxed silhouette with bold graphic lettering and worn denim stitching.", listOf("Vintage", "Streetwear")),
        RobloxSkinItem("s6", "Golden Dragon Robe", "Shirts", "Classic Wear", "638102948", R.drawable.shirt_img_6, "Regal black silk tunic accented with shimmering golden dragon embroidery.", listOf("Gold", "Royal", "Anime")),
        RobloxSkinItem("s7", "Flannel Grunge Overshirt", "Shirts", "Classic Wear", "719283019", R.drawable.shirt_img_7, "Layered red and black plaid overshirt over a washed charcoal distressed undershirt.", listOf("Grunge", "Plaid", "Casual")),
        RobloxSkinItem("s8", "Tactical Spec-Ops Vest", "Shirts", "Classic Wear", "829103948", R.drawable.shirt_img_8, "Military ballistic plate carrier with modular pouches, radio strap, and duty badges.", listOf("Military", "Tactical")),

        // Pants
        RobloxSkinItem("p1", "Ripped Biker Jeans", "Pants", "Denim", "192837465", R.drawable.pant_img_1, "Washed black slim denim featuring articulated knee ribbing and silver zipper details.", listOf("Denim", "Ripped", "Biker")),
        RobloxSkinItem("p2", "Cyber Cargo Joggers", "Pants", "Streetwear", "283746519", R.drawable.pant_img_2, "Baggy tactical joggers with oversized side pockets and neon strap fasteners.", listOf("Cargo", "Cyber", "Street")),
        RobloxSkinItem("p3", "Sneakerhead Trackpants", "Pants", "Sport", "374651928", R.drawable.pant_img_3, "Side-striped athletic trackpants matched with high-top basketball kicks.", listOf("Track", "Sport", "Sneakers")),
        RobloxSkinItem("p4", "Anime Warrior Leggings", "Pants", "Anime", "465192837", R.drawable.pant_img_4, "High-mobility combat pants with armor shinguards and kunai leg holsters.", listOf("Anime", "Warrior", "Combat")),
        RobloxSkinItem("p5", "Pastel Pleated Skirt", "Pants", "Aesthetic", "519283746", R.drawable.pant_img_5, "High-waisted school uniform pleated skirt paired with dark knee-high socks.", listOf("Cute", "Aesthetic", "Pastel")),
        RobloxSkinItem("p6", "Distressed Denim Flares", "Pants", "Denim", "628374910", R.drawable.pant_img_6, "Classic vintage blue jeans with knee tears and white skater skate shoes.", listOf("Denim", "Skater", "Vintage")),

        // Hair
        RobloxSkinItem("h1", "Spiky Anime Shonen Hair", "Hair", "Hairstyles", "719203948", R.drawable.hair_img_1, "Dynamic gravity-defying spiky hair for energetic battle anime avatars.", listOf("Anime", "Boy", "Spiky")),
        RobloxSkinItem("h2", "Messy Skater Undercut", "Hair", "Hairstyles", "829104958", R.drawable.hair_img_2, "Textured messy fringe paired with clean faded sides. Most popular boy skin style.", listOf("Messy", "Boy", "Street")),
        RobloxSkinItem("h3", "Pastel Twin Pigtails", "Hair", "Hairstyles", "938201948", R.drawable.hair_img_3, "Soft wavy twin pigtails with cute ribbon clips and face-framing bangs.", listOf("Cute", "Girl", "Pastel")),
        RobloxSkinItem("h4", "Cyberpunk Neon Fade", "Hair", "Hairstyles", "102938475", R.drawable.hair_img_4, "Two-tone gradient fade with luminous neon tips for futuristic outfits.", listOf("Neon", "Cyber", "Fade")),
        RobloxSkinItem("h5", "Royal Crowned Waves", "Hair", "Hairstyles", "203948576", R.drawable.hair_img_5, "Long flowing wavy locks crowned with subtle princess curls.", listOf("Royal", "Girl", "Aesthetic")),
        RobloxSkinItem("h6", "Ninja Topknot Ponytail", "Hair", "Hairstyles", "304958671", R.drawable.hair_img_6, "Traditional high samurai topknot with trailing strands in motion.", listOf("Ninja", "Samurai", "Anime")),

        // Hats & Heads
        RobloxSkinItem("hd1", "Chiseled Hero Head", "Head", "Heads & Hats", "405968712", R.drawable.head_chiseled, "Sharp defined jawline classic masculine character head.", listOf("Head", "Classic")),
        RobloxSkinItem("hd2", "Cheeks Cute Face Head", "Head", "Heads & Hats", "506978823", R.drawable.head_cheeks, "Soft rounded cheekbones for aesthetic girl and boy avatars.", listOf("Head", "Cute")),
        RobloxSkinItem("hd3", "Demon Horns Crown", "Head", "Hats & Horns", "607989934", R.drawable.head_classic_img_1, "Obsidian curved demon horns with glowing molten ember tips.", listOf("Horns", "Dark", "Goth")),
        RobloxSkinItem("hd4", "Cyber Samurai Helm", "Head", "Hats & Horns", "708990045", R.drawable.head_classic_img_2, "Full-face cybernetic visor helm with targeting HUD optics.", listOf("Helmet", "Cyber", "SciFi")),

        // Back Accessories
        RobloxSkinItem("b1", "Dual Obsidian Katanas", "Accessories", "Back Gear", "819001156", R.drawable.back_img_1, "Twin sheath katanas crisscrossed across the back with braided silk cords.", listOf("Katana", "Ninja", "Weapon")),
        RobloxSkinItem("b2", "Fallen Angel Wings", "Accessories", "Back Gear", "920112267", R.drawable.back_img_2, "Large feathered black angelic wings with dark aura particle effects.", listOf("Wings", "Angel", "Dark")),
        RobloxSkinItem("b3", "Cyberpunk Neon Jetpack", "Accessories", "Back Gear", "131223378", R.drawable.back_img_3, "Compact booster thruster rig with glowing exhaust manifolds.", listOf("Jetpack", "Cyber", "SciFi")),
        RobloxSkinItem("b4", "Tactical Survival Backpack", "Accessories", "Back Gear", "242334489", R.drawable.back_img_4, "Heavy-duty canvas military bag with bedroll and gear carabiners.", listOf("Backpack", "Tactical")),

        // Emotes
        RobloxSkinItem("e1", "Victory Pop Dance", "Emotes", "Animations", "353445590", R.drawable.emote_img_1, "High-energy rhythmic celebratory dance move with arms swing and spin.", listOf("Dance", "Victory", "Popular")),
        RobloxSkinItem("e2", "Ninja Flip & Somersault", "Emotes", "Animations", "464556601", R.drawable.emote_img_2, "Agile backflip into fighting stance with ground slam finish.", listOf("Flip", "Ninja", "Action")),
        RobloxSkinItem("e3", "Levitate Zen Idle", "Emotes", "Animations", "575667712", R.drawable.emote_img_3, "Hover off the ground in a peaceful cross-legged meditative state.", listOf("Float", "Zen", "Magic")),
        RobloxSkinItem("e4", "Hype Crowd Wave", "Emotes", "Animations", "686778823", R.drawable.emote_img_4, "Get the entire server hyped up with dynamic double hand waves.", listOf("Wave", "Crowd", "Fun")),

        // Faces
        RobloxSkinItem("f1", "Confident Smirk Expression", "Faces", "Classic Faces", "797889934", R.drawable.face_classic_img_1, "Subtle charming smirk with narrowed determined eyes.", listOf("Smirk", "Anime")),
        RobloxSkinItem("f2", "Starry Eyes Joy Face", "Faces", "Classic Faces", "808990045", R.drawable.face_classic_img_2, "Big sparkling anime eyes with blushed cheeks of excitement.", listOf("Cute", "Stars", "Girl")),
        RobloxSkinItem("f3", "Battle Scar Grin", "Faces", "Classic Faces", "919001156", R.drawable.face_classic_img_3, "Rugged warrior grin with a slash scar over the left brow.", listOf("Warrior", "Scar", "Boy")),
        RobloxSkinItem("f4", "Aesthetic Blush Smile", "Faces", "Classic Faces", "120112267", R.drawable.face_classic_img_4, "Minimalist soft smile with gentle pastel cheek blush.", listOf("Aesthetic", "Soft", "Pastel"))
    )

    fun getItemsByCategory(catKey: String): List<RobloxSkinItem> {
        return if (catKey.equals("all", ignoreCase = true)) {
            allSkins
        } else {
            allSkins.filter { it.category.equals(catKey, ignoreCase = true) }
        }
    }
}
