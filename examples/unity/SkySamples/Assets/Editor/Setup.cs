using System.Collections.Generic;
using System.IO;
using UnityEditor;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.HighDefinition;

/// Builds the Sky Glass source player around Unity's own sample scenes (the HDRP sample scene template and the
/// HDRP package's Water and Environment samples): Unity -batchmode -executeMethod Setup.Build
public static class Setup
{
    public static void Build()
    {
        PlayerSettings.SetGraphicsAPIs(BuildTarget.StandaloneLinux64, new[] { GraphicsDeviceType.Vulkan });
        PlayerSettings.runInBackground = true;
        PlayerSettings.productName = "SkySource";

        // The water samples need the water system, which the template's quality levels leave off.
        foreach (var guid in AssetDatabase.FindAssets("t:HDRenderPipelineAsset"))
        {
            var hd = AssetDatabase.LoadAssetAtPath<HDRenderPipelineAsset>(AssetDatabase.GUIDToAssetPath(guid));
            if (hd == null) continue;
            var so = new SerializedObject(hd);
            var prop = so.FindProperty("m_RenderPipelineSettings.supportWater");
            if (prop != null) { prop.boolValue = true; so.ApplyModifiedPropertiesWithoutUndo(); }
            Debug.Log("SETUP water " + (prop != null ? "enabled" : "setting not found") + " in " + AssetDatabase.GUIDToAssetPath(guid));
        }

        // Menu tiles: unlit, lit only by their label texture, and not dimmed by the scene's exposure.
        Directory.CreateDirectory("Assets/Resources/Mats");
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

        var scenes = new List<string> { "Assets/Main.unity" };
        foreach (var name in SceneMenu.Files)
        {
            string found = null;
            foreach (var guid in AssetDatabase.FindAssets(name + " t:Scene"))
            {
                string path = AssetDatabase.GUIDToAssetPath(guid);
                if (Path.GetFileNameWithoutExtension(path) == name && path.StartsWith("Assets/")) found = path;
            }
            Debug.Log("SETUP scene " + name + " -> " + (found ?? "NOT FOUND"));
            if (found != null) scenes.Add(found);
        }

        var report = BuildPipeline.BuildPlayer(scenes.ToArray(), "Build/skysource.x86_64", BuildTarget.StandaloneLinux64, BuildOptions.None);
        Debug.Log("SETUP build result " + report.summary.result + " errors " + report.summary.totalErrors + " size " + report.summary.totalSize);
        EditorApplication.Exit(report.summary.result == UnityEditor.Build.Reporting.BuildResult.Succeeded ? 0 : 1);
    }
}
