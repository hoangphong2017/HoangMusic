package vn.hoang.music

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

class Row(
    val title: String,
    val sub: String,
    val right: String,
    val iconRes: Int,
    val pos: Int,
    val song: Song?,
    val groupKey: String?
)

class RowAdapter(private val onClick: (Row) -> Unit, private val onLong: (Row) -> Unit) : RecyclerView.Adapter<RowAdapter.VH>() {
    private var rows: List<Row> = emptyList()
    private var playingId: Long = -1L
    private var selection: Set<Long> = emptySet()
    private var selecting = false

    fun setSelection(sel: Set<Long>, active: Boolean) {
        selection = HashSet(sel)
        selecting = active
        notifyDataSetChanged()
    }

    fun submit(r: List<Row>) {
        rows = r
        notifyDataSetChanged()
    }

    fun setPlaying(id: Long) {
        if (id != playingId) {
            playingId = id
            notifyDataSetChanged()
        }
    }

    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.icon)
        val title: TextView = v.findViewById(R.id.title)
        val sub: TextView = v.findViewById(R.id.sub)
        val right: TextView = v.findViewById(R.id.right)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false))

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val r = rows[position]
        h.title.text = r.title
        h.sub.text = r.sub
        h.right.text = r.right
        val picked = selecting && r.song != null && r.song.id in selection
        h.icon.setImageResource(if (picked) R.drawable.ic_check else r.iconRes)
        h.itemView.isActivated = picked
        val playing = r.song != null && r.song.id == playingId
        val color = ContextCompat.getColor(h.itemView.context, if (playing) R.color.accent else R.color.text)
        h.title.setTextColor(color)
        h.itemView.setOnClickListener { onClick(r) }
        h.itemView.setOnLongClickListener { onLong(r); true }
    }
}
