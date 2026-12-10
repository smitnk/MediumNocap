package com.smitnk.easymocap.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConfigLoaderTest {

    private fun resolveAssetFile(relativePath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relativePath"),
            File("app/src/main/assets/$relativePath")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset '$relativePath' from working dir '${File(".").absolutePath}'")
    }

    @Test
    fun parseRealMocapIndex_parsesCorePresetsCleanly() {
        val indexFile = resolveAssetFile("easymocap/config/mocap_index.yml")
        val presets = ConfigLoader.parseMocapIndex(indexFile.readText(Charsets.UTF_8))

        assertTrue("Expected at least 15 presets in mocap_index.yml", presets.size >= 15)
        val byId = presets.associateBy { it.id }

        val smpl3d = byId["smpl-3d"]
        assertNotNull("smpl-3d preset should exist", smpl3d)
        assertEquals("Fitting SMPL to 3D body keypoints", smpl3d!!.comment)
        assertEquals("config/data/mv1p.yml", smpl3d.dataConfigPath)
        assertEquals("config/fit/mv1p3d.yml", smpl3d.expConfigPath)
        assertEquals("config/model/smpl.yml", smpl3d.modelConfigPath)
        assertTrue(smpl3d.optExp.isEmpty())

        val monoSmpl = byId["mono-smpl"]
        assertNotNull("mono-smpl preset should exist", monoSmpl)
        assertEquals("Fitting SMPL to monocular videos", monoSmpl!!.comment)
        assertEquals("config/data/multivideo.yml", monoSmpl.dataConfigPath)
        assertEquals("config/model/smpl.yml", monoSmpl.modelConfigPath)
        assertEquals("config/fit/1v1p.yml", monoSmpl.expConfigPath)

        val mirrorSmpl = byId["mirror-smpl"]
        assertNotNull("mirror-smpl preset should exist", mirrorSmpl)
        assertEquals("Fitting SMPL to mirror", mirrorSmpl!!.comment)
        assertEquals("config/data/multivideo-mirror.yml", mirrorSmpl.dataConfigPath)
        assertEquals("config/model/smpl.yml", mirrorSmpl.modelConfigPath)
        assertEquals("config/fit/1v1p-mirror-direct.yml", mirrorSmpl.expConfigPath)

        val smpl3dMp = byId["smpl-3d-mp"]
        assertNotNull("smpl-3d-mp preset should exist", smpl3dMp)
        assertEquals("config/data/mvmp.yml", smpl3dMp!!.dataConfigPath)
        assertEquals("config/fit/mv1p3d.yml", smpl3dMp.expConfigPath)
        assertEquals("config/model/smpl.yml", smpl3dMp.modelConfigPath)
    }

    @Test
    fun parseRealMocapIndex_parsesOptExpOverrides() {
        val indexFile = resolveAssetFile("easymocap/config/mocap_index.yml")
        val byId = ConfigLoader.parseMocapIndex(indexFile.readText(Charsets.UTF_8))
            .associateBy { it.id }

        val monoFast = byId["mono-smpl-fast"]!!
        assertEquals("20.", monoFast.optExp["args.stages.joints.loss.smoothposes.weight"])
        assertEquals("10000.", monoFast.optExp["args.stages.joints.loss.k2d.weight"])

        val monoRotate = byId["mono-smpl-rotate"]!!
        assertEquals("0.5", monoRotate.optExp["args.stages.camera.loss.smoothRh.weight"])
        assertEquals("10", monoRotate.optExp["args.stages.joints.repeat"])

        val monoRobust = byId["mono-smpl-robust"]!!
        assertEquals("100.", monoRobust.optExp["args.stages.joints.loss.k2d.weight"])
        assertEquals("gm", monoRobust.optExp["args.stages.joints.loss.k2d.args.norm"])

        val mpUnsync = byId["smpl-3d-mp-unsync"]!!
        assertEquals(
            "fvab,fvpnb->fvpna",
            mpUnsync.optExp["args.stages.fitBodySync.loss.k2d.args.einsum"]
        )
    }

    @Test
    fun configNode_mergeFromList_appliesDotPathOverrides() {
        val fitFile = resolveAssetFile("easymocap/config/fit/1v1p.yml")
        val cfg = ConfigLoader.loadFromFile(fitFile)

        // Baseline values from 1v1p.yml
        assertEquals(100.0f, cfg.getFloat("args.stages.joints.loss.smoothposes.weight"), 1e-4f)
        assertEquals(1000.0f, cfg.getFloat("args.stages.joints.loss.k2d.weight"), 1e-4f)
        assertEquals(2, cfg.getInt("args.stages.joints.repeat"))
        assertEquals("l2", cfg.getString("args.stages.joints.loss.k2d.args.norm"))

        // Apply EasyMocap opt_exp-style dot-path overrides
        cfg.mergeFromList(
            listOf(
                "args.stages.joints.loss.smoothposes.weight", "20.",
                "args.stages.joints.loss.k2d.weight", "10000.",
                "args.stages.joints.repeat", "10",
                "args.stages.joints.loss.k2d.args.norm", "gm",
                "args.stages.joints.loss.k2d.args.unproj", "false"
            )
        )

        assertEquals(20.0f, cfg.getFloat("args.stages.joints.loss.smoothposes.weight"), 1e-4f)
        assertEquals(10000.0f, cfg.getFloat("args.stages.joints.loss.k2d.weight"), 1e-4f)
        assertEquals(10, cfg.getInt("args.stages.joints.repeat"))
        assertEquals("gm", cfg.getString("args.stages.joints.loss.k2d.args.norm"))
        assertFalse(cfg.getBoolean("args.stages.joints.loss.k2d.args.unproj", true))
    }

    @Test(expected = IllegalArgumentException::class)
    fun configNode_mergeFromList_rejectsOddLengthList() {
        val cfg = ConfigNode()
        cfg.mergeFromList(listOf("args.batch_size"))
    }

    @Test
    fun configNode_mergeFromMap_andYamlRoundTrip() {
        val base = ConfigLoader.loadFromFile(resolveAssetFile("easymocap/config/model/smpl.yml"))
        assertEquals("easymocap.bodymodel.smpl.SMPLModel", base.getString("module"))
        assertEquals(10, base.getInt("args.NUM_SHAPES"))
        assertTrue(base.getBoolean("args.use_pose_blending"))

        base.mergeFromMap(
            mapOf(
                "args" to mapOf(
                    "device" to "cpu",
                    "NUM_SHAPES" to 16
                )
            )
        )

        assertEquals("cpu", base.getString("args.device"))
        assertEquals(16, base.getInt("args.NUM_SHAPES"))
        // Untouched sibling key must remain intact
        assertTrue(base.getBoolean("args.use_pose_blending"))

        val yamlOut = base.toYamlString()
        val reparsed = ConfigLoader.parseYaml(yamlOut)
        assertEquals("cpu", reparsed.getString("args.device"))
        assertEquals(16, reparsed.getInt("args.NUM_SHAPES"))
        assertNotNull(reparsed.getNode("args"))
    }
}
