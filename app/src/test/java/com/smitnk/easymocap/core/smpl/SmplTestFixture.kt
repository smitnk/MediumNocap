package com.smitnk.easymocap.core.smpl

/** The numerical test fixture contains generated arrays and no licensed body weights. */
internal fun loadSyntheticSmplModel(): SmplBodyModel = SmplBodyModel().apply {
    val stream = checkNotNull(javaClass.getResourceAsStream("/smpl/synthetic_smpl.npz"))
    loadModel(stream)
}
