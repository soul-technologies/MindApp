package com.soultechnologies.soulmind

import android.content.SharedPreferences

/**
 * Every knob the reply engine has, in one place, with the default picked for a 4 GB phone.
 * The settings screen writes these; the engine reads them when it loads and whenever one changes.
 */
class Tuning(private val prefs: SharedPreferences) {

    data class Knob(
        val key: String,
        val label: String,
        val note: String,
        val def: Float,
        val whole: Boolean = false,
        val low: Float = 0f,
        val high: Float = 0f
    )

    val knobs: List<Knob> get() = DEFAULTS

    fun get(k: Knob): Float =
        if (k.whole) prefs.getInt(key(k.key), k.def.toInt()).toFloat()
        else prefs.getFloat(key(k.key), k.def)

    fun set(k: Knob, v: Float) {
        if (k.whole) prefs.edit().putInt(key(k.key), v.toInt()).apply()
        else prefs.edit().putFloat(key(k.key), v).apply()
    }

    fun reset() {
        val e = prefs.edit()
        for (k in knobs) e.remove(key(k.key))
        e.apply()
    }

    private fun key(k: String) = "t_$k"

    val temp: Float get() = get(knobs[0])
    val topK: Int get() = get(knobs[1]).toInt()
    val topP: Float get() = get(knobs[2])
    val minP: Float get() = get(knobs[3])
    val penaltyLastN: Int get() = get(knobs[4]).toInt()
    val repeat: Float get() = get(knobs[5])
    val freq: Float get() = get(knobs[6])
    val present: Float get() = get(knobs[7])
    val dryMult: Float get() = get(knobs[8])
    val dryBase: Float get() = get(knobs[9])
    val dryAllowed: Int get() = get(knobs[10]).toInt()
    val dryLastN: Int get() = get(knobs[11]).toInt()
    val ctx: Int get() = get(knobs[12]).toInt()
    val maxNew: Int get() = get(knobs[13]).toInt()
    val threads: Int get() = get(knobs[14]).toInt()

    companion object {
        /** The defaults the app ships with: his own tuned values, so «رجّع الافتراضي» returns these. */
        val DEFAULTS: List<Knob> = listOf(

            Knob("temp", "الحرارة", "أعلى = ردود متنوعة وأجرأ. أقل = ثابتة ومكررة. فوق ١.٢ بيبدأ يهذي.", 0.90f),
            Knob("top_k", "أعلى ك كلمة", "بيختار من أحسن عدد كلمات. أقل = أدق وأمل، أكتر = أوسع.", 20f, true),
            Knob("top_p", "أعلى ب", "زي الفلتر: ١.٠ يعني مفيش استبعاد. أقل = محافظ.", 1.00f),
            Knob("min_p", "أقل ب", "بيدّي الكلمات القريبة فرصة حتى لو بعيدة عن الأول. ٠ = مقفول.", 0f),
            Knob("pen_n", "طول الذاكرة للتكرار", "كام كلمة يرجع لها عشان يعاقب التكرار. ١٠٢٤ يخليه يشوف ردوده السابقة.", 1024f, true),
            Knob("repeat", "عقاب التكرار", "١ = مقفول. أعلى = بيمنع نفسه يكرر نفس الكلمة.", 1.20f),
            Knob("freq", "عقاب التكرار الكثير", "كل مرة تتكرر الكلمة بيتعاقب أكتر. ٠.١ خفيف.", 0.1f),
            Knob("present", "عقاب الوجود", "أي كلمة ظهرت قبل كده بتاخد عقاب مرة واحدة. ٠ = مقفول.", 0f),
            Knob("dry_mult", "دراي", "بيمنع تكرار جملة كاملة زي ما حصل قبل كده. ٠ = مقفول.", 1.00f),
            Knob("dry_base", "دراي أساس", "قوة المنع كل ما الجملة تطول. ٢.٠ متوازن.", 2.00f),
            Knob("dry_len", "دراي أقل طول", "أقل عدد كلمات يعتبره جملة مكررة. ٢ كويس.", 2f, true),
            Knob("dry_n", "دراي الذاكرة", "كام كلمة يرجع لها دراي. ١٠٢٤ يغطي المحادثة.", 1024f, true),
            Knob("ctx", "حجم السياق", "أكبر ذاكرة للمحادثة. أكبر منه يهنج على ٤ جيجا، وأصغر تنسى أسرع.", 3072f, true),
            Knob("max_new", "أقصى طول للرد", "أكتر عدد كلمات في الرد الواحد. أقل = أسرع.", 300f, true),
            Knob("threads", "الأنوية", "أكتر = أسرع وسخان أكتر. القراءة بتاخد أنوية أقل من الكتابة عشان الشاشة تفضل سريعة.", 4f, true)
    
        )
    }
}
