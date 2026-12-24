package com.nutra.app.domain.intelligence

/**
 * Turkish culinary, allergen, and edibility token lexicons used by [FoodCulinaryClassifier]
 * and [PortionConstraintResolver].
 *
 * Word-bounded token arrays (`*_WORD_TOKENS`) require space-padded matching (`" $normName "`)
 * to prevent false substring hits (e.g., `" dana "` vs `"Adana"`, `" un "` vs `"sunum"`,
 * `" bal "` vs `"balık"`, `" lor "` vs `"kalori"`, `" ton "` vs `"karton"`).
 */
internal object CulinaryLexicon {

    fun containsAnyToken(text: String, tokens: Array<String>): Boolean {
        for (token in tokens) {
            if (text.contains(token)) return true
        }
        return false
    }

    val INGREDIENT_ONLY_SUBSTRING_TOKENS = arrayOf(
        "aycicek yagi", "aycicekyagi", "zeytinyagi", "tereyagi", "margarin", "pane harci", "dokme cay",
        "bulyon", "nisasta", "kabartma", "toz seker", "esmer seker",
        "sirke", "nar eksisi", "ketcap", "mayonez", "hardal", "salca", "bugday unu",
        "misir unu", "tam bugday unu", "galeta unu", "kakao tozu",
        "karabiber", "kimyon", "pul biber", "sumak", "nane kuru", "sogan", "sarimsak",
    )
    val INGREDIENT_ONLY_WORD_TOKENS = arrayOf(
        " un ", " tuz ", " maya ", " krema ", " baharat ", " kekik ",
    )
    val COOKED_MEAT_HINT_TOKENS = arrayOf("pismis", "kavrulmus", "kavurma", "izgara", "haslama", "firin", "sote")
    val COOKED_VEG_DISH_HINT_TOKENS = arrayOf("yemegi", "musakka", "kizartma", "dolma", "sarma", "pilaki", "guvec", "turlu", "sote")
    val NON_BREAKFAST_SALAD_MEZE_TOKENS = arrayOf(
        "amerikan", "patates salata", "patlican salata", "ton balikli", "tavuklu salata",
        "piyaz", "humus", "acili ezme", "tursu", "rus salata", "saksuka",
    )
    val RAW_LEMON_WORD_TOKENS = arrayOf(" limon ")
    val ALCOHOL_WORD_TOKENS = arrayOf(" bira ", " sarap ", " raki ", " viski ", " votka ", " cin ", " likor ", " sampanya ", " tekila ", " kokteyl ", " alkol ")
    val PORK_TOKENS = arrayOf("domuz", "bacon", "prosciutto", "pancetta", "pork", "lard", "domuz jambon", "domuz sosis", "domuz salam")
    val DRY_OR_EXCLUDED_DRINK_TOKENS = arrayOf(
        "dokme cay", "poset cay", "granul kahve", "turk kahvesi kuru",
        "enerji icecegi", "red bull",
    )
    val HERB_OR_CHILI_VEG_TOKENS = arrayOf("maydanoz", "dereotu", "nane", "aci biber")
    val RAW_EDIBLE_VEG_TOKENS = arrayOf(
        "domates", "salatalik", "marul", "roka", "havuc",
        "tere", "turp", "semizotu", "avokado", "yesil biber", "kapya", "carliston", "sivri biber",
        "gobek", "kivircik", "kirmizi lahana",
    )
    val DAIRY_ROLE_TOKENS = arrayOf("yogurt", "ayran", "kefir", "haydari", "peynir", "kasar", "ezine", "labne")
    val DAIRY_ROLE_WORD_TOKENS = arrayOf(" lor ", " cacik ")
    val PROTEIN_DRINK_TOKENS = arrayOf("sut", "ayran", "kefir", "probiyotik", "protein")
    val CARB_SIDE_DISH_TOKENS = arrayOf("pilav", "makarna", "eriste", "kuskus", "patates", "kisir", "bulgur", "sehriye")
    val LIGHT_VEG_DISH_TOKENS = arrayOf("zeytinyagli", "salata", "brokoli", "ispanak", "kabak", "taze fasulye", "bamya", "pirasa", "enginar", "kereviz", "semizotu", "bezelye")
    val EGG_MAIN_TOKENS = arrayOf("yumurta", "omlet", "menemen", "cilbir")
    val OAT_CEREAL_TOKENS = arrayOf("yulaf", "musli", "granola", "gevrek", "corn flakes", "cheerios")
    val OLIVE_FAT_TOKENS = arrayOf("zeytin", "avokado", "fistik ezmesi", "badem ezmesi", "tahin")
    val SWEET_SPREAD_BREAKFAST_TOKENS = arrayOf("recel", "pekmez", "helva", "nutella", "sarelle", "banada", "findik kremasi")
    val PASTRY_MAIN_TOKENS = arrayOf("borek", "gozleme", "lahmacun", "pide", "pizza", "tost", "sandvic")
    val NUT_SEED_TOKENS = arrayOf("badem", "ceviz", "findik", "fistik", "kaju", "cekirdek", "chia", "keten", "kabak cekirdegi", "ezme")
    val PACKAGED_SNACK_TOKENS = arrayOf("biskuvi", "cips", "gofret", "cikolata", "kraker")
    val PACKAGED_SNACK_WORD_TOKENS = arrayOf(" bar ")
    val FAST_FOOD_TOKENS = arrayOf("hamburger", "cheeseburger", "pizza", "hot dog", "nugget", "patates kizartma", "sandvic")
    val PROCESSED_MEAT_TOKENS = arrayOf("salam", "sosis", "sucuk", "nugget", "jambon", "pepperoni")

    val FISH_TOKENS = arrayOf("balik", "baligi", "somon", "levrek", "cipura", "hamsi", "palamut", "sardalya", "uskumru", "karides", "kalamar", "midye", "alabalik", "istavrit", "mezgit", "lufer")
    val FISH_WORD_TOKENS = arrayOf(" ton ")
    val POULTRY_TOKENS = arrayOf("tavuk", "tavugu", "pilic", "pilici", "hindi", "banvit", "keskinoglu")
    val EXPLICIT_RED_MEAT_TOKENS = arrayOf(
        "kuzu", "sigir", "pastirma", "sucuk", "sucugu", "salam", "sosis", "jambon", "pepperoni",
        "et sote", "kiymali", "kiyma", "kavurma", "antrikot", "bonfile", "biftek", "pirzola",
        "iskembe", "kelle", "paca", "iskender", "tas kebabi", "adana kebap", "adana durum",
        "urfa kebap", "urfa durum", "beyti",
        "karniyarik", "hunkar", "alinazik", "manti", "lahmacun", "dugun corbasi", "icli kofte",
    )
    val EXPLICIT_RED_MEAT_WORD_TOKENS = arrayOf(" dana ", " etli ")
    val GENERIC_MEAT_DISH_TOKENS = arrayOf("kofte", "kebap", "doner", "hamburger", "tantuni")
    // Do NOT include "sebzeli" or bare "soya" here — "Sebzeli Tavuk" and "Soya Soslu Dana Eti" contain meat!
    val PLANT_PROTEIN_TOKENS = arrayOf("bitkisel", "vegan", "soya kofte", "soya kiyma", "soya eti", "tofu", "tempeh", "seitan", "etsiz")
    val HONEY_WORD_TOKENS = arrayOf(" bal ", " bali ", " balli ")
    val HONEY_SUBSTRING_TOKENS = arrayOf("cicek bali", "cam bali", "suzme bal", "karakovan")
    val PLANT_MILK_TOKENS = arrayOf("badem sutu", "yulaf sutu", "soya sutu", "hindistan cevizi sutu", "bitkisel sut", "yulafli icecek")
    val DAIRY_ALLERGEN_TOKENS = arrayOf(
        "sut", "sutu", "yogurt", "yogurdu", "peynir", "ayran", "kefir", "kasar", "ezine", "labne",
        "krema", "tereyag", "cacik", "haydari", "kaymak", "sutlac", "muhallebi", "kazandibi",
        "dondurma", "whey", "tulum", "hellim", "cheddar", "mozzarella", "yayla corbasi",
        "kremali", "manti", "alinazik", "hunkar", "iskender", "milk", "probiyotik",
        "kunefe", "puding", "danette", "cornetto", "magnum", "algida", "kinder", "nutella", "sarelle", "banada",
    )
    val DAIRY_ALLERGEN_WORD_TOKENS = arrayOf(" lor ")
    val GLUTEN_ALLERGEN_TOKENS = arrayOf(
        "ekmek", "ekmegi", "bugday", "bulgur", "makarna", "borek", "boregi", "simit", "simidi", "pogaca", "gozleme",
        "katmer", "manti", "lahmacun", "pide", "pizza", "hamburger", "tost", "sandvic",
        "biskuvi", "kraker", "popkek", "pasta", "baklava", "kuskus", "sehriye", "eriste",
        "tarhana", "galeta", "lavas", "yufka", "arpa sehriye", "cavdar", "irmik", "gevrek", "gevregi",
        "musli", "granola", "gofret", "kurabiye", "waffle", "krep", "pankek", "ezogelin",
        "nugget", "icli kofte", "kisir", "cig kofte", "mercimek kofte", "kepekli",
        "kunefe", "kadayif", "sekerpare", "lokma", "cornetto", "un helva", "un corba", "un kurabiye",
        "yulaf", "bazlama", "acma", "pisi", "kruvasan", "grissini", "etimek", "spagetti", "lazanya", "noodle", "tortilla", "wrap",
    )
    val GLUTEN_ALLERGEN_WORD_TOKENS = arrayOf(" kek ", " keki ", " arpa ", " unlu ")
    val EGG_ALLERGEN_TOKENS = arrayOf("yumurta", "omlet", "menemen", "cilbir", "mayonez", "krep", "pankek", "waffle", "popkek", "manti")
    val EGG_ALLERGEN_WORD_TOKENS = arrayOf(" kek ", " keki ")
    val TREE_NUT_ALLERGEN_TOKENS = arrayOf(
        "badem", "ceviz", "findik", "antep fistigi", "sam fistigi", "kaju", "kuruyemis",
        "asorti", "pikan", "fistikli", "kestane", "nutella", "sarelle", "banada", "kinder",
    )
    val PEANUT_ALLERGEN_TOKENS = arrayOf("yer fistik", "yer fistigi", "fistik ezme", "fistik ezmeli")
    val SOY_ALLERGEN_TOKENS = arrayOf("soya", "tofu", "edamame")
    val SESAME_ALLERGEN_TOKENS = arrayOf("susam", "tahin", "humus", "simit", "simidi", "kurek helva", "yaz helva")
    val SESAME_WORD_TOKENS = arrayOf(" susam ")
    val LEGUME_ALLERGEN_TOKENS = arrayOf("mercimek", "fasulye", "nohut", "barbunya", "bezelye", "bakla", "borulce", "humus", "falafel", "ezogelin", "soya")
}
