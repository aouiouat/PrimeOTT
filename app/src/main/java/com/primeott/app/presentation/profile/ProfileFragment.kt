package com.primeott.app.presentation.profile

import android.app.Activity
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.primeott.app.R
import com.primeott.app.presentation.auth.ProfileSettingsBinder

class ProfileFragment : Fragment() {

    private var rootViewRef: View? = null

    private val photoLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && context != null) {
            ProfileSettingsBinder.handlePickedPhoto(requireContext(), rootViewRef, res.data?.data)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_profile_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        rootViewRef = view
        (activity as? com.primeott.app.MainActivity)?.attachBottomBarScrollBehavior(view)
        ProfileSettingsBinder.bind(
            hostContext = requireContext(),
            rootView = view,
            hostActivity = activity,
            isStandalone = false,
            photoPickLauncher = photoLauncher
        )
    }

    override fun onResume() {
        super.onResume()
        val v = rootViewRef
        if (!isHidden && v != null && context != null) {
            ProfileSettingsBinder.bind(
                hostContext = requireContext(),
                rootView = v,
                hostActivity = activity,
                isStandalone = false,
                photoPickLauncher = photoLauncher
            )
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        val v = rootViewRef
        if (!hidden && v != null && context != null) {
            ProfileSettingsBinder.bind(
                hostContext = requireContext(),
                rootView = v,
                hostActivity = activity,
                isStandalone = false,
                photoPickLauncher = photoLauncher
            )
        }
    }

    companion object {
        fun newInstance(): ProfileFragment = ProfileFragment()
    }
}