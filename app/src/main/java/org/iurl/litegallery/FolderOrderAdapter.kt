package org.iurl.litegallery

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import org.iurl.litegallery.databinding.ItemFolderOrderBinding

/** The grid stays on its committed ListAdapter snapshot until the editor succeeds. */
internal class FolderOrderAdapter(private val draft: FolderOrderDraft) :
    RecyclerView.Adapter<FolderOrderAdapter.Holder>() {

    private val helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
    ) {
        override fun isLongPressDragEnabled() = false

        override fun canDropOver(
            recyclerView: RecyclerView, current: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
        ) = draft.canMove(current.bindingAdapterPosition, target.bindingAdapterPosition)

        // The default callback waits until the dragged edge passes the entire next row.
        // Accept a center-to-center gesture, including when the path wraps to a second line.
        override fun chooseDropTarget(
            selected: RecyclerView.ViewHolder,
            dropTargets: MutableList<RecyclerView.ViewHolder>,
            curX: Int,
            curY: Int
        ): RecyclerView.ViewHolder? {
            val current = selected.itemView
            return dropTargets.firstOrNull { target ->
                val view = target.itemView
                val middle = view.top + view.height / 2
                if (curY > current.top) view.top > current.top && curY + current.height >= middle
                else view.top < current.top && curY <= middle
            }
        }

        override fun onMove(
            recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
        ) = move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
    })

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) = helper.attachToRecyclerView(recyclerView)
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) = helper.attachToRecyclerView(null)

    private fun move(from: Int, to: Int): Boolean {
        if (!draft.move(from, to)) return false
        notifyItemMoved(from, to)
        // Only the endpoints can gain or lose a neighbor at the section boundary.
        notifyItemChanged(from, true)
        notifyItemChanged(to, true)
        return true
    }

    override fun getItemCount() = draft.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemFolderOrderBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(position)

    inner class Holder(private val row: ItemFolderOrderBinding) : RecyclerView.ViewHolder(row.root) {
        init {
            row.orderHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && bindingAdapterPosition != RecyclerView.NO_POSITION) {
                    helper.startDrag(this)
                }
                false
            }
            row.orderUp.setOnClickListener { move(bindingAdapterPosition, bindingAdapterPosition - 1) }
            row.orderDown.setOnClickListener { move(bindingAdapterPosition, bindingAdapterPosition + 1) }
        }

        fun bind(position: Int) {
            val item = draft[position]
            val context = itemView.context
            row.orderName.text = item.name
            row.orderName.contentDescription =
                if (item.pinned) context.getString(R.string.folder_pinned_description, item.name) else null
            row.orderName.setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (item.pinned) R.drawable.ic_folder_pin else 0, 0, 0, 0
            )
            row.orderPath.text = item.path
            row.orderUp.contentDescription = context.getString(R.string.folder_order_up, item.name)
            row.orderDown.contentDescription = context.getString(R.string.folder_order_down, item.name)
            val up = draft.canMove(position, position - 1)
            val down = draft.canMove(position, position + 1)
            row.orderUp.available(up)
            row.orderDown.available(down)
            row.orderHandle.available(up || down)
        }

        private fun View.available(enabled: Boolean) {
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.3f
        }
    }
}
