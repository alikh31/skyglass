using System.Collections.Generic;
using UnityEditor;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.HighDefinition;

/// Builds the Sky Glass test source player: Unity -batchmode -executeMethod Setup.Build
public static class Setup
{
    public static void Build()
    {
        PlayerSettings.colorSpace = ColorSpace.Linear;
        PlayerSettings.SetGraphicsAPIs(BuildTarget.StandaloneLinux64, new[] { GraphicsDeviceType.Vulkan });
        PlayerSettings.runInBackground = true;
        PlayerSettings.productName = "SkySource";

        System.IO.Directory.CreateDirectory("Assets/Settings");
        System.IO.Directory.CreateDirectory("Assets/Resources/Mats");
        var hd = AssetDatabase.LoadAssetAtPath<HDRenderPipelineAsset>("Assets/Settings/HDRP.asset");
        if (hd == null)
        {
            hd = ScriptableObject.CreateInstance<HDRenderPipelineAsset>();
            AssetDatabase.CreateAsset(hd, "Assets/Settings/HDRP.asset");
        }
        var so = new SerializedObject(hd);
        foreach (var name in new[] { "supportSSR", "supportSSGI", "supportSSAO", "supportVolumetrics", "supportShadowMask" })
        {
            var prop = so.FindProperty("m_RenderPipelineSettings." + name);
            if (prop != null) prop.boolValue = name != "supportShadowMask";
            else Debug.LogWarning("SETUP no HDRP setting " + name);
        }
        so.ApplyModifiedPropertiesWithoutUndo();
        GraphicsSettings.defaultRenderPipeline = hd;
        QualitySettings.renderPipeline = hd;

        Mat("Floor", new Color(0.03f, 0.035f, 0.04f), 0.0f, 0.93f, Color.black);
        Mat("Stone", new Color(0.55f, 0.52f, 0.48f), 0.0f, 0.35f, Color.black);
        Mat("Gold", new Color(1.0f, 0.77f, 0.34f), 1.0f, 0.88f, Color.black);
        Mat("Chrome", new Color(0.92f, 0.92f, 0.92f), 1.0f, 0.97f, Color.black);
        Mat("Copper", new Color(0.95f, 0.64f, 0.54f), 1.0f, 0.75f, Color.black);
        Mat("Red", new Color(0.7f, 0.05f, 0.05f), 0.0f, 0.8f, Color.black);
        Mat("Blue", new Color(0.05f, 0.2f, 0.7f), 0.0f, 0.6f, Color.black);
        Mat("White", new Color(0.85f, 0.85f, 0.85f), 0.0f, 0.5f, Color.black);
        Mat("GlowCyan", Color.black, 0.0f, 0.5f, new Color(0.1f, 0.9f, 1.0f) * 40f);
        Mat("GlowMagenta", Color.black, 0.0f, 0.5f, new Color(1.0f, 0.15f, 0.8f) * 40f);
        Mat("GlowWarm", Color.black, 0.0f, 0.5f, new Color(1.0f, 0.6f, 0.25f) * 40f);
        Mat("GlowGreen", Color.black, 0.0f, 0.5f, new Color(0.3f, 1.0f, 0.35f) * 40f);
        Mat("Wet", new Color(0.02f, 0.02f, 0.025f), 0.0f, 0.96f, Color.black);
        Mat("Asphalt", new Color(0.05f, 0.05f, 0.06f), 0.0f, 0.35f, Color.black);
        Mat("Grass", new Color(0.12f, 0.3f, 0.06f), 0.0f, 0.1f, Color.black);
        Mat("Bark", new Color(0.2f, 0.12f, 0.07f), 0.0f, 0.1f, Color.black);
        Mat("Leaf", new Color(0.08f, 0.28f, 0.07f), 0.0f, 0.25f, Color.black);
        Mat("GlowWhite", Color.black, 0.0f, 0.5f, Color.white * 30f);
        // Menu tiles: unlit, lit only by their label texture, and not dimmed by the scene's exposure.
        var label = AssetDatabase.LoadAssetAtPath<Material>("Assets/Resources/Mats/Label.mat");
        if (label == null)
        {
            label = new Material(Shader.Find("HDRP/Unlit"));
            AssetDatabase.CreateAsset(label, "Assets/Resources/Mats/Label.mat");
        }
        label.SetColor("_UnlitColor", Color.black);
        label.SetColor("_EmissiveColor", Color.white * 1.6f);
        label.SetTexture("_EmissiveColorMap", Texture2D.whiteTexture);
        label.SetFloat("_EmissiveExposureWeight", 0f);
        HDMaterial.ValidateMaterial(label);
        EditorUtility.SetDirty(label);
        AssetDatabase.SaveAssets();

        var scene = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
        new GameObject("SkySource").AddComponent<SkySourceServer>();
        EditorSceneManager.SaveScene(scene, "Assets/Main.unity");

        var report = BuildPipeline.BuildPlayer(new[] { "Assets/Main.unity" }, "Build/skysource.x86_64",
            BuildTarget.StandaloneLinux64, BuildOptions.None);
        Debug.Log("SETUP build result " + report.summary.result + " errors " + report.summary.totalErrors
            + " size " + report.summary.totalSize);
        EditorApplication.Exit(report.summary.result == UnityEditor.Build.Reporting.BuildResult.Succeeded ? 0 : 1);
    }

    static void Mat(string name, Color baseColor, float metallic, float smoothness, Color emissive)
    {
        string path = "Assets/Resources/Mats/" + name + ".mat";
        var m = AssetDatabase.LoadAssetAtPath<Material>(path);
        if (m == null)
        {
            m = new Material(Shader.Find("HDRP/Lit"));
            AssetDatabase.CreateAsset(m, path);
        }
        m.SetColor("_BaseColor", baseColor);
        m.SetFloat("_Metallic", metallic);
        m.SetFloat("_Smoothness", smoothness);
        m.SetColor("_EmissiveColor", emissive);
        HDMaterial.ValidateMaterial(m);
        EditorUtility.SetDirty(m);
    }
}
