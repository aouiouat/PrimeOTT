package com.primeott.app.presentation.watch

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.primeott.app.R

class WatchRoomsFragment : Fragment() {

    private var controller: WatchTogetherController? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.activity_watch_room, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<View>(R.id.lobbyScrollView)?.let { lobbyScroll ->
            (activity as? com.primeott.app.MainActivity)?.attachBottomBarScrollBehavior(lobbyScroll)
        }
        controller = WatchTogetherController(
            hostContext = requireContext(),
            rootView = view,
            hostActivity = activity,
            isStandaloneActivity = false
        ).also { it.init() }
    }

    fun isInActiveRoom(): Boolean = controller?.currentRoom != null

    override fun onResume() {
        super.onResume()
        if (!isHidden) {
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
        (activity as? com.primeott.app.MainActivity)?.setBottomNavVisible(true)
        controller?.release()
        controller = null
        super.onDestroyView()
    }

    companion object {
        fun newInstance(): WatchRoomsFragment = WatchRoomsFragment()
    }
}