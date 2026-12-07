package app.wakelark.settings

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import android.widget.TextView
import app.wakelark.R
import com.google.android.material.slider.Slider

/**
 * A slider with its name on the left and its current value on the right, in a view of its
 * own, so a long name never pushes the value onto a second line. The Slider's range comes
 * from XML (`app:sliderFrom/To/Step/Value`), or from [useStops] for a duration; the activity writes [valueView]'s text.
 */
class SliderRow @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private val titleView: TextView
    private val summaryView: TextView
    val valueView: TextView
    val slider: Slider

    init {
        orientation = VERTICAL
        val d = resources.displayMetrics.density
        setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        android.view.LayoutInflater.from(context).inflate(R.layout.view_slider_row, this, true)
        titleView = findViewById(R.id.row_title)
        valueView = findViewById(R.id.row_value)
        summaryView = findViewById(R.id.row_summary)
        slider = findViewById(R.id.row_slider)
        // Several rows share these inner ids; their values come from preferences, not from view state.
        listOf(titleView, valueView, summaryView, slider).forEach { it.isSaveEnabled = false }
        val a = context.obtainStyledAttributes(attrs, R.styleable.SliderRow)
        try {
            titleView.text = a.getString(R.styleable.SliderRow_rowTitle)
            setSummary(a.getString(R.styleable.SliderRow_rowSummary))
            findViewById<InfoButton>(R.id.row_info).bind(titleView.text, a.getString(R.styleable.SliderRow_rowInfo))
            val from = a.getFloat(R.styleable.SliderRow_sliderFrom, 0f)
            val to = a.getFloat(R.styleable.SliderRow_sliderTo, 100f)
            slider.valueFrom = from
            slider.valueTo = to
            slider.stepSize = a.getFloat(R.styleable.SliderRow_sliderStep, 0f)
            slider.value = a.getFloat(R.styleable.SliderRow_sliderValue, from).coerceIn(from, to)
        } finally { a.recycle() }
    }

    private var stops: List<Float>? = null

    /**
     * The slider moves between [values] (see [DurationStops]) instead of along its range, one tick per stop, and the
     * bubble over the thumb shows [label] while it is dragged. [value] reads and writes the duration, not the position.
     */
    fun useStops(values: List<Float>, label: (Float) -> String) {
        stops = values
        slider.valueFrom = 0f
        slider.valueTo = (values.size - 1).toFloat()
        slider.stepSize = 1f
        slider.value = 0f
        slider.setLabelFormatter { label(values[Math.round(it)]) }
    }

    /** The duration at the thumb; set, a value between stops shows at the nearest one. */
    var value: Float
        get() = stops?.let { it[Math.round(slider.value)] } ?: slider.value
        set(v) { slider.value = stops?.let { DurationStops.nearest(it, v).toFloat() } ?: v }

    /** [f] gets [value] (the duration, not the position) and whether the user moved it. */
    fun onChange(f: (value: Float, fromUser: Boolean) -> Unit) = slider.addOnChangeListener { _, _, fromUser -> f(value, fromUser) }

    fun setTitle(text: CharSequence) { titleView.text = text }

    /** A line under the name saying what the slider does, so no slider stands without words. */
    fun setSummary(text: CharSequence?) {
        summaryView.text = text
        summaryView.visibility = if (text.isNullOrBlank()) android.view.View.GONE else android.view.View.VISIBLE
    }

    fun setValueText(text: CharSequence) {
        valueView.text = text
        slider.contentDescription = "${titleView.text}, $text"
    }
}
