package com.v2ray.ang.ui

import android.os.Bundle
import android.view.View
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.databinding.ActivityCheckUpdateBinding
import com.v2ray.ang.handler.V2RayNativeManager
import com.v2ray.ang.update.UpdatePrompts

class CheckUpdateActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityCheckUpdateBinding.inflate(layoutInflater)
        setContentViewWithToolbar(binding.root, showHomeAsUp = true, title = getString(R.string.update_check_for_update))
        val prompts = UpdatePrompts(this)
        lifecycle.addObserver(prompts)
        binding.layoutCheckUpdate.setOnClickListener { prompts.refresh() }
        binding.checkPreRelease.visibility = View.GONE
        binding.tvVersion.text = "v${BuildConfig.VERSION_NAME} (${V2RayNativeManager.getLibVersion()})"
    }
}
