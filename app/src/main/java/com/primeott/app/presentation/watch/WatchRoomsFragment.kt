package com.primeott.app.presentation.watch

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.primeott.app.R

class WatchRoomsFragment : Fragment() {

    private var controller: WatchTogetherController? = null
    private var maintenanceOverlay: com.primeott.app.presentation.common.SectionMaintenanceOverlay? = null
    private var innerWatchView: View? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val wrapper = android.widget.FrameLayout(requireContext()).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val content = inflater.inflate(R.layout.activity_watch_room, wrapper, false)
        innerWatchView = content
        wrapper.addView(content)
        return wrapper
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val content = innerWatchView ?: view
        content.findViewById<View>(R.id.lobbyScrollView)?.let { lobbyScroll ->
            (activity as? com.primeott.app.MainActivity)?.attachBottomBarScrollBehavior(lobbyScroll)
        }
        controller = WatchTogetherController(
            hostContext = requireContext(),
            rootView = content,
            hostActivity = activity,
            isStandaloneActivity = false
        ).also { it.init() }

        if (view is ViewGroup) {
            maintenanceOverlay = com.primeott.app.presentation.common.SectionMaintenanceOverlay(
                context = requireContext(),
                sectionKey = com.primeott.app.data.remote.SessionManager.SECTION_WATCH_TOGETHER,
                bottomClearanceDp = 92,
                showBackButton = false,
                onStateChanged = { locked ->
                    if (locked) {
                        (activity as? com.primeott.app.MainActivity)?.setBottomNavVisible(true)
                    } else {
                        (activity as? com.primeott.app.MainActivity)?.ensureBottomNavState()
                    }
                }
            ).also { it.attachTo(view) }
        }
    }

    fun isInActiveRoom(): Boolean = controller?.currentRoom != null

    override fun onResume() {
        super.onResume()
        if (!isHidden) {
            maintenanceOverlay?.refresh()
            controller?.onLobbyVisibilityChanged(true)
            if (!isInActiveRoom()) {
                (activity as? com.primeott.app.MainActivity)?.setBottomNavVisible(true)
            }
        }
    }

    override fun onPause() {
        controller?.onLobbyVisibilityChanged(false)
        super.onPause()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) maintenanceOverlay?.refresh()
        controller?.onLobbyVisibilityChanged(!hidden)
        if (!hidden && !isInActiveRoom()) {
            (activity as? com.primeott.app.MainActivity)?.setBottomNavVisible(true)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.onOrientationChanged(newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        controller?.onPictureInPictureModeChanged(isInPictureInPictureMode)
    }

    override fun onDestroyView() {
        maintenanceOverlay?.detach()
        maintenanceOverlay = null
        innerWatchView = null
        (activity as? com.primeott.app.MainActivity)?.setBottomNavVisible(true)
        controller?.release()
        controller = null
        super.onDestroyView()
    }

    companion object {
        fun newInstance(): WatchRoomsFragment = WatchRoomsFragment()
    }
}