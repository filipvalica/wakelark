package app.wakelark.ui

import android.animation.ObjectAnimator
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.wakelark.R
import app.wakelark.settings.SettingsManager
import io.noties.markwon.Markwon

/**
 * RecyclerView adapter for chat messages.
 * Supports four view types:
 *   VIEW_TYPE_USER   — user bubble, right-aligned, primary color
 *   VIEW_TYPE_ASSISTANT — assistant bubble, left-aligned, light gray
 *   VIEW_TYPE_TYPING — typing indicator, left-aligned
 *   VIEW_TYPE_AUDIO — player card for an [[audio:]] file (AudioViewHolder)
 *   VIEW_TYPE_PART — /part approval card: the render and a View 3D button (PartViewHolder)
 */
class ChatAdapter(
    private val onListChanged: (isEmpty: Boolean) -> Unit = {},
    private var userBubbleColor: Int  // Android color int for user's chat bubble background
) : ListAdapter<ChatMessage, RecyclerView.ViewHolder>(ChatDiffCallback()) {

    enum class TypingLabel {
        THINKING,
        SPEAKING
    }

    companion object {
        const val VIEW_TYPE_USER = 0
        const val VIEW_TYPE_ASSISTANT = 1
        const val VIEW_TYPE_TYPING = 2
        const val VIEW_TYPE_AUDIO = 3
        const val VIEW_TYPE_PART = 4
        // Sentinel text for the typing indicator — invisible Unicode blank
        const val TYPING_PLACEHOLDER = "\u2800"
        private const val AUDIO_PAYLOAD = "audio"
    }

    private var hasTypingIndicator = false
    private var typingLabel: TypingLabel = TypingLabel.THINKING
    private var markwon: Markwon? = null
    private var isMarkdownEnabled = true

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        val settings = SettingsManager.getInstance(recyclerView.context)
        isMarkdownEnabled = settings.isMarkdownEnabled()
        if (isMarkdownEnabled) {
            markwon = Markwon.create(recyclerView.context)
        }
    }

    override fun getItemViewType(position: Int): Int {
        val item = getItem(position)
        return when {
            item.text == TYPING_PLACEHOLDER -> VIEW_TYPE_TYPING
            item.audio != null -> VIEW_TYPE_AUDIO
            item.partImage != null -> VIEW_TYPE_PART
            item.isUser -> VIEW_TYPE_USER
            else -> VIEW_TYPE_ASSISTANT
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_USER -> UserMessageViewHolder(
                inflater.inflate(R.layout.item_message_user, parent, false)
            )
            VIEW_TYPE_ASSISTANT -> AssistantMessageViewHolder(
                inflater.inflate(R.layout.item_message_assistant, parent, false)
            )
            VIEW_TYPE_TYPING -> TypingViewHolder(
                inflater.inflate(R.layout.item_message_typing, parent, false)
            )
            VIEW_TYPE_AUDIO -> AudioViewHolder(inflater.inflate(R.layout.item_message_audio, parent, false))
            VIEW_TYPE_PART -> PartViewHolder(inflater.inflate(R.layout.item_message_part, parent, false))
            else -> throw IllegalArgumentException("Unknown view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = getItem(position)
        when (holder) {
            is UserMessageViewHolder -> holder.bind(item)
            is AssistantMessageViewHolder -> holder.bind(item, markwon)
            is TypingViewHolder -> holder.bind(typingLabel)
            is AudioViewHolder -> holder.bind(item, audioState)
            is PartViewHolder -> holder.bind(item)
        }
    }

    /** The player's state, pushed by MainActivity as it changes; only the audio cards are redrawn. */
    var audioState: ChatAudio.State = ChatAudio.State()
        set(value) {
            val before = field
            field = value
            // A position tick changes only the playing card; a new file also redraws the one that stopped.
            val touched = setOfNotNull(value.path, before.path.takeIf { it != value.path })
            currentList.forEachIndexed { i, m -> if (m.audio != null && m.audio in touched) notifyItemChanged(i, AUDIO_PAYLOAD) }
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (holder is AudioViewHolder && payloads.contains(AUDIO_PAYLOAD)) holder.bind(getItem(position), audioState)
        else super.onBindViewHolder(holder, position, payloads)
    }

    class AudioViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val btn: android.widget.ImageButton = itemView.findViewById(R.id.btnAudioPlay)
        private val title: TextView = itemView.findViewById(R.id.tvAudioTitle)
        private val seek: android.widget.SeekBar = itemView.findViewById(R.id.seekAudio)
        private val time: TextView = itemView.findViewById(R.id.tvAudioTime)
        private var dragging = false
        private var path: String? = null

        init {
            // Set once: bind runs on every position tick while a file plays.
            btn.setOnClickListener { path?.let { ChatAudio.toggle(itemView.context, it) } }
            seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: android.widget.SeekBar, p: Int, fromUser: Boolean) = Unit
                override fun onStartTrackingTouch(b: android.widget.SeekBar) { dragging = true }
                override fun onStopTrackingTouch(b: android.widget.SeekBar) { dragging = false; ChatAudio.seekTo(b.progress) }
            })
        }

        fun bind(msg: ChatMessage, s: ChatAudio.State) {
            val path = msg.audio ?: return
            this.path = path
            val mine = s.path == path
            title.text = AudioTag.title(path)
            val playing = mine && s.status == ChatAudio.Status.PLAYING
            btn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            btn.contentDescription = itemView.context.getString(if (playing) R.string.audio_pause else R.string.audio_play)
            seek.isEnabled = mine && s.durationMs > 0
            if (!dragging) { seek.max = if (mine) s.durationMs.coerceAtLeast(1) else 1; seek.progress = if (mine) s.positionMs else 0 }
            val tapToPlay = itemView.context.getString(R.string.audio_tap_to_play)
            time.text = if (!mine) tapToPlay else s.cardLine(tapToPlay, itemView.context.getString(R.string.audio_downloading, s.downloadedPct))
        }
    }

    class PartViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val render: ImageView = itemView.findViewById(R.id.ivPartRender)
        private val view3d: android.widget.Button = itemView.findViewById(R.id.btnPartView3d)

        fun bind(msg: ChatMessage) {
            val url = msg.modelUrl
            ChatPhotos.bindRemote(render, msg.partImage ?: return)
            view3d.visibility = if (url == null) View.GONE else View.VISIBLE
            // Both the button and a tap on the render open the viewer.
            val open = View.OnClickListener { url?.let { ModelTag.open(itemView.context, it) } }
            view3d.setOnClickListener(open)
            render.setOnClickListener(if (url == null) null else open)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is TypingViewHolder) holder.stopAnimation()
        super.onViewRecycled(holder)
    }

    // Fires after every submitList, with or without a commit callback. Overriding only the
    // one-argument submitList missed the callback form, so the accent rebind's clear showed
    // the empty-state overlay and the reload never hid it.
    override fun onCurrentListChanged(previousList: List<ChatMessage>, currentList: List<ChatMessage>) {
        onListChanged(currentList.isEmpty())
    }

    private fun dpToPx(dp: Float, context: android.content.Context): Float {
        return dp * context.resources.displayMetrics.density
    }

    /**
     * Update the user bubble accent color at runtime (called on return from Settings).
     * Uses notifyDataSetChanged() to refresh all visible bubbles with the new color.
     */
    fun updateUserBubbleColor(color: Int) {
        userBubbleColor = color
        notifyDataSetChanged()
    }

    // --- ViewHolders ---

    inner class UserMessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvMessage: TextView = itemView.findViewById(R.id.tvUserMessage)
        private val tvTime: TextView = itemView.findViewById(R.id.tvUserTime)
        private val llPhotos: LinearLayout = itemView.findViewById(R.id.llUserPhotos)

        fun bind(msg: ChatMessage) {
            ChatPhotos.bind(llPhotos, msg.images)
            tvMessage.text = msg.text
            tvTime.text = msg.formattedTime
            // Show error messages (failed API delivery) in red to indicate failure
            if (msg.isError) {
                tvMessage.setTextColor(ContextCompat.getColor(itemView.context, R.color.error))
            } else {
                tvMessage.setTextColor(ContextCompat.getColor(itemView.context, R.color.chat_bubble_user_text))
            }
            // Tint bg_message_user (same padding and corners as bg_message_assistant) with the accent color via setTintList.
            val userBubbleDrawable = ContextCompat.getDrawable(itemView.context, R.drawable.bg_message_user)
            if (userBubbleDrawable != null) {
                val tinted = userBubbleDrawable.mutate()
                tinted.setTintList(android.content.res.ColorStateList.valueOf(userBubbleColor))
                tvMessage.background = tinted
            } else {
                // Fallback: build gradient drawable (may have different visual width)
                val bubbleDrawable = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(18f, itemView.context)
                    setColor(userBubbleColor)
                }
                tvMessage.background = bubbleDrawable
            }
        }
    }

    class AssistantMessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvMessage: TextView = itemView.findViewById(R.id.tvAssistantMessage)
        private val tvTime: TextView = itemView.findViewById(R.id.tvAssistantTime)

        fun bind(msg: ChatMessage, markwon: Markwon?) {
            if (markwon != null) {
                markwon.setMarkdown(tvMessage, msg.text)
            } else {
                tvMessage.text = msg.text
            }
            tvTime.text = msg.formattedTime
        }
    }

    class TypingViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvTypingLabel: TextView = itemView.findViewById(R.id.tvTypingLabel)
        private val dot1: View = itemView.findViewById(R.id.dot1)
        private val dot2: View = itemView.findViewById(R.id.dot2)
        private val dot3: View = itemView.findViewById(R.id.dot3)
        private val animators = mutableListOf<ObjectAnimator>()

        fun bind(label: TypingLabel) {
            val textRes = when (label) {
                TypingLabel.THINKING -> R.string.typing_assistant_thinking
                TypingLabel.SPEAKING -> R.string.typing_assistant_speaking
            }
            tvTypingLabel.text = AssistantNameUi.named(itemView.context, textRes)
            startDotAnimation()
        }

        fun stopAnimation() {
            animators.forEach { it.cancel() }
            animators.clear()
            listOf(dot1, dot2, dot3).forEach { it.translationY = 0f }
        }

        private fun startDotAnimation() {
            stopAnimation()
            listOf(dot1, dot2, dot3).forEachIndexed { index, dot ->
                val animator = ObjectAnimator.ofFloat(dot, "translationY", 0f, -8f).apply {
                    duration = 400
                    startDelay = index * 150L
                    repeatCount = ObjectAnimator.INFINITE
                    repeatMode = ObjectAnimator.REVERSE
                    interpolator = AccelerateDecelerateInterpolator()
                }
                animators.add(animator)
                animator.start()
            }
        }
    }

    // --- Public API ---

    /**
     * Show "the assistant is typing" as the last list item. Idempotent.
     */
    fun showTypingIndicator(label: TypingLabel = TypingLabel.THINKING) {
        typingLabel = label
        if (hasTypingIndicator) return
        hasTypingIndicator = true
        submitList(currentList + ChatMessage(text = TYPING_PLACEHOLDER, isUser = false))
    }

    /**
     * Remove the typing indicator. Idempotent.
     */
    fun hideTypingIndicator() {
        if (!hasTypingIndicator) return
        hasTypingIndicator = false
        submitList(currentList.filter { it.text != TYPING_PLACEHOLDER })
    }

    /**
     * Add a user message bubble to the list.
     */
    fun addUserMessage(text: String) {
        submitList(currentList + ChatMessage(text = text, isUser = true))
    }

    private class ChatDiffCallback : DiffUtil.ItemCallback<ChatMessage>() {
        override fun areItemsTheSame(oldItem: ChatMessage, newItem: ChatMessage): Boolean =
            oldItem.timestamp == newItem.timestamp && oldItem.text == newItem.text

        override fun areContentsTheSame(oldItem: ChatMessage, newItem: ChatMessage): Boolean =
            oldItem == newItem
    }
}
