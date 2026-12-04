using System.Collections.Generic;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.HighDefinition;

/// Builds the test scenes from code. Contract world (east, north, up) maps to Unity (x, z, y); the head is at
/// eye height above the origin. Everything of a scene hangs under one root, so scenes can be swapped at runtime.
public static class SceneBuilder
{
    public const float EyeHeight = 1.6f;
    public static readonly string[] Names = { "GALLERY", "TERRACE", "NEON CITY", "SPACE", "FOREST" };
    public static readonly string[] Cycle = { "Gold", "Chrome", "Copper", "Red", "Blue", "GlowCyan", "GlowMagenta", "GlowWarm" };
    static readonly string[] Glows = { "GlowCyan", "GlowMagenta", "GlowWarm", "GlowGreen" };
    static readonly Color[] GlowColors = { new Color(0.1f, 0.9f, 1f), new Color(1f, 0.15f, 0.8f), new Color(1f, 0.6f, 0.25f), new Color(0.3f, 1f, 0.35f) };
    static readonly Dictionary<string, Material> mats = new Dictionary<string, Material>();
    public static readonly List<Transform> Orbiters = new List<Transform>();
    static Transform root;

    public static Material Mat(string name)
    {
        if (!mats.TryGetValue(name, out var m)) mats[name] = m = Resources.Load<Material>("Mats/" + name);
        return m;
    }

    static GameObject Prim(PrimitiveType t, string mat, Vector3 pos, Vector3 scale, Quaternion? rot = null)
    {
        var go = GameObject.CreatePrimitive(t);
        go.transform.SetParent(root, false);
        go.transform.SetPositionAndRotation(pos, rot ?? Quaternion.identity);
        go.transform.localScale = scale;
        go.GetComponent<Renderer>().sharedMaterial = Mat(mat);
        return go;
    }

    static Light AddLight(string name, LightType type, Vector3 pos, Quaternion rot, LightUnit unit, float intensity, Color color, bool shadows)
    {
        var go = new GameObject(name);
        go.transform.SetParent(root, false);
        go.transform.SetPositionAndRotation(pos, rot);
        var l = go.AddComponent<Light>();
        l.type = type;
        go.AddComponent<HDAdditionalLightData>();
        l.lightUnit = unit;
        l.intensity = intensity;
        l.color = color;
        l.shadows = shadows ? LightShadows.Soft : LightShadows.None;
        return l;
    }

    /// Fixed exposure everywhere: automatic exposure adapts over time, which a jumping camera upsets.
    static VolumeProfile Volume(float exposure)
    {
        var go = new GameObject("Volume");
        go.transform.SetParent(root, false);
        var vol = go.AddComponent<Volume>();
        vol.isGlobal = true;
        var p = ScriptableObject.CreateInstance<VolumeProfile>();
        vol.sharedProfile = p;
        p.Add<Bloom>(false).intensity.Override(0.2f);
        p.Add<ScreenSpaceAmbientOcclusion>(false).intensity.Override(0.7f);
        p.Add<MotionBlur>(false).intensity.Override(0f);
        var exp = p.Add<Exposure>(false);
        exp.mode.Override(ExposureMode.Fixed);
        exp.fixedExposure.Override(exposure);
        return p;
    }

    static void NightSky(VolumeProfile p, Color top, Color middle)
    {
        p.Add<VisualEnvironment>(false).skyType.Override((int)SkyType.Gradient);
        var sky = p.Add<GradientSky>(false);
        sky.top.Override(top);
        sky.middle.Override(middle);
        sky.bottom.Override(Color.black);
    }

    static void DaySky(VolumeProfile p, float fogDistance, Quaternion sunRotation, float lux, Color sunColor)
    {
        p.Add<VisualEnvironment>(false).skyType.Override((int)SkyType.PhysicallyBased);
        p.Add<PhysicallyBasedSky>(false);
        var fog = p.Add<Fog>(false);
        fog.enabled.Override(true);
        fog.meanFreePath.Override(fogDistance);
        fog.enableVolumetricFog.Override(false);
        var sun = AddLight("Sun", LightType.Directional, Vector3.up * 10, sunRotation, LightUnit.Lux, lux, sunColor, true);
        sun.GetComponent<HDAdditionalLightData>().interactsWithSky = true;
    }

    static void AddOrbiters(PrimitiveType t, float size, params string[] materials)
    {
        foreach (var m in materials) Orbiters.Add(Prim(t, m, new Vector3(0, 2.6f, 2.6f), Vector3.one * size).transform);
    }

    public static void Build(int scene)
    {
        if (root != null) Object.Destroy(root.gameObject);
        root = new GameObject("World").transform;
        Orbiters.Clear();
        switch (scene)
        {
            case 2: Terrace(); break;
            case 3: NeonCity(); break;
            case 4: Space(); break;
            case 5: Forest(); break;
            default: Gallery(); break;
        }
    }

    /// Night: a ring of pedestals with spheres of different materials under spot lights, glowing bars around.
    static void Gallery()
    {
        var p = Volume(3.2f);
        NightSky(p, new Color(0.0f, 0.004f, 0.02f), new Color(0.01f, 0.012f, 0.03f));
        Prim(PrimitiveType.Plane, "Floor", Vector3.zero, new Vector3(12, 1, 12));
        string[] order = { "Gold", "Chrome", "Copper", "Red", "Blue", "White" };
        for (int i = 0; i < 12; i++)
        {
            float a = i * Mathf.PI / 6f, r = 4.5f;
            var pos = new Vector3(Mathf.Sin(a) * r, 0, Mathf.Cos(a) * r);
            Prim(PrimitiveType.Cube, "Stone", pos + Vector3.up * 0.5f, new Vector3(0.7f, 1.0f, 0.7f), Quaternion.Euler(0, i * 30, 0));
            Prim(PrimitiveType.Sphere, order[i % order.Length], pos + Vector3.up * 1.45f, Vector3.one * 0.9f);
            if (i % 2 == 0)
                AddLight("Spot" + i, LightType.Spot, pos * 0.75f + Vector3.up * 5f,
                    Quaternion.LookRotation(pos + Vector3.up * 1.2f - (pos * 0.75f + Vector3.up * 5f)), LightUnit.Lumen, 9000,
                    new Color(1f, 0.93f, 0.82f), true).spotAngle = 50;
        }
        for (int i = 0; i < 16; i++)
        {
            float a = (i + 0.5f) * Mathf.PI / 8f, r = 8.5f;
            var pos = new Vector3(Mathf.Sin(a) * r, 2.2f, Mathf.Cos(a) * r);
            Prim(PrimitiveType.Cube, Glows[i % 4], pos, new Vector3(0.12f, 4.4f, 0.12f));
            if (i % 2 == 0) AddLight("Glow" + i, LightType.Point, pos * 0.93f, Quaternion.identity, LightUnit.Lumen, 2500, GlowColors[i % 4], false);
        }
        AddOrbiters(PrimitiveType.Cube, 0.25f, "Chrome", "GlowWarm", "Chrome", "GlowWarm", "Chrome");
    }

    /// Low sun over a wide reflective terrace: columns, beams, haze, a distant skyline.
    static void Terrace()
    {
        var p = Volume(12f);
        DaySky(p, 90f, Quaternion.Euler(9f, 205f, 0f), 45000, new Color(1f, 0.82f, 0.62f));
        Prim(PrimitiveType.Plane, "Floor", Vector3.zero, new Vector3(12, 1, 12));
        for (int side = -1; side <= 1; side += 2)
            for (int i = 0; i < 9; i++)
            {
                var basePos = new Vector3(side * 4.2f, 0, -12f + i * 3.5f);
                Prim(PrimitiveType.Cylinder, "Stone", basePos + Vector3.up * 2.2f, new Vector3(0.55f, 2.2f, 0.55f));
                Prim(PrimitiveType.Cube, "Stone", basePos + Vector3.up * 4.55f, new Vector3(1.0f, 0.3f, 1.0f));
                if (i % 2 == 0) Prim(PrimitiveType.Sphere, side < 0 ? "Gold" : "Copper", basePos + new Vector3(-side * 1.3f, 0.45f, 0), Vector3.one * 0.9f);
            }
        for (int i = 0; i < 9; i++)
            Prim(PrimitiveType.Cube, "Stone", new Vector3(0, 4.95f, -12f + i * 3.5f), new Vector3(9.4f, 0.35f, 0.7f));
        var rnd = new System.Random(4);
        for (int i = 0; i < 70; i++)
        {
            float a = (float)(rnd.NextDouble() * Mathf.PI * 2), r = 38f + (float)rnd.NextDouble() * 40f;
            float h = 4f + (float)rnd.NextDouble() * 22f, w = 3f + (float)rnd.NextDouble() * 5f;
            Prim(PrimitiveType.Cube, i % 7 == 0 ? "Chrome" : "White", new Vector3(Mathf.Sin(a) * r, h / 2, Mathf.Cos(a) * r), new Vector3(w, h, w),
                Quaternion.Euler(0, (float)rnd.NextDouble() * 90f, 0));
        }
        AddOrbiters(PrimitiveType.Sphere, 0.45f, "Chrome", "Red", "Blue", "Gold");
    }

    /// Night street between towers with glowing signs over a wet road.
    static void NeonCity()
    {
        var p = Volume(3.4f);
        NightSky(p, new Color(0.005f, 0.005f, 0.03f), new Color(0.03f, 0.01f, 0.05f));
        Prim(PrimitiveType.Plane, "Wet", Vector3.zero, new Vector3(14, 1, 14));
        var rnd = new System.Random(7);
        for (int side = -1; side <= 1; side += 2)
            for (int i = 0; i < 10; i++)
            {
                float z = -36f + i * 8f, h = 10f + (float)rnd.NextDouble() * 22f;
                Prim(PrimitiveType.Cube, "Asphalt", new Vector3(side * 8.5f, h / 2, z), new Vector3(7f, h, 6.5f));
                for (int k = 0; k < 4; k++)
                {
                    int g = rnd.Next(4);
                    float y = 1.5f + (float)rnd.NextDouble() * (h - 3f);
                    Prim(PrimitiveType.Cube, Glows[g], new Vector3(side * 4.93f, y, z + ((float)rnd.NextDouble() - 0.5f) * 4f),
                        new Vector3(0.1f, 0.4f + (float)rnd.NextDouble() * 1.6f, 0.8f + (float)rnd.NextDouble() * 2.6f));
                    if (k == 0) AddLight("Sign", LightType.Point, new Vector3(side * 4.2f, Mathf.Min(y, 5f), z), Quaternion.identity, LightUnit.Lumen, 5000, GlowColors[g], false);
                }
            }
        Prim(PrimitiveType.Cube, "GlowCyan", new Vector3(0, 16f, 62f), new Vector3(1.2f, 32f, 1.2f));
        Prim(PrimitiveType.Cube, "GlowMagenta", new Vector3(0, 12f, -62f), new Vector3(1.2f, 24f, 1.2f));
        AddOrbiters(PrimitiveType.Cube, 0.22f, "GlowMagenta", "GlowCyan", "GlowWarm", "GlowGreen");
    }

    /// A platform in orbit: a planet and a moon, drifting rocks, stars all around.
    static void Space()
    {
        var p = Volume(3.2f);
        NightSky(p, Color.black, Color.black);
        AddLight("Sun", LightType.Directional, Vector3.up * 10, Quaternion.Euler(25f, 140f, 0f), LightUnit.Lux, 90, Color.white, true);
        Prim(PrimitiveType.Cylinder, "Chrome", new Vector3(0, -0.05f, 0), new Vector3(3f, 0.05f, 3f)).name = "Plane";
        Prim(PrimitiveType.Sphere, "Blue", new Vector3(-60f, 30f, 140f), Vector3.one * 90f);
        Prim(PrimitiveType.Sphere, "Stone", new Vector3(45f, 55f, 120f), Vector3.one * 14f);
        var rnd = new System.Random(11);
        for (int i = 0; i < 90; i++)
        {
            float a = (float)(rnd.NextDouble() * Mathf.PI * 2), r = 8f + (float)rnd.NextDouble() * 14f;
            var pos = new Vector3(Mathf.Sin(a) * r, EyeHeight - 2.5f + (float)rnd.NextDouble() * 6f, Mathf.Cos(a) * r);
            Prim(i % 3 == 0 ? PrimitiveType.Cube : PrimitiveType.Sphere, i % 5 == 0 ? "Copper" : "Stone", pos,
                Vector3.one * (0.3f + (float)rnd.NextDouble() * 1.3f), Quaternion.Euler(rnd.Next(360), rnd.Next(360), rnd.Next(360)));
        }
        for (int i = 0; i < 350; i++)
        {
            float z = (float)rnd.NextDouble() * 2f - 1f, a = (float)(rnd.NextDouble() * Mathf.PI * 2), s = Mathf.Sqrt(1 - z * z);
            var star = Prim(PrimitiveType.Sphere, "GlowWhite", new Vector3(s * Mathf.Cos(a), z, s * Mathf.Sin(a)) * 300f + Vector3.up * EyeHeight,
                Vector3.one * (0.5f + (float)rnd.NextDouble() * 1.2f));
            Object.Destroy(star.GetComponent<Collider>());
            star.GetComponent<Renderer>().shadowCastingMode = ShadowCastingMode.Off;
        }
        AddOrbiters(PrimitiveType.Sphere, 0.4f, "Gold", "Chrome", "Copper", "Chrome");
    }

    /// Daylight clearing: trees, rocks, light haze.
    static void Forest()
    {
        var p = Volume(13.2f);
        DaySky(p, 140f, Quaternion.Euler(42f, 130f, 0f), 90000, new Color(1f, 0.96f, 0.88f));
        Prim(PrimitiveType.Plane, "Grass", Vector3.zero, new Vector3(16, 1, 16));
        var rnd = new System.Random(21);
        for (int i = 0; i < 80; i++)
        {
            float a = (float)(rnd.NextDouble() * Mathf.PI * 2), r = 4.5f + (float)rnd.NextDouble() * 50f, h = 3f + (float)rnd.NextDouble() * 4f;
            var pos = new Vector3(Mathf.Sin(a) * r, 0, Mathf.Cos(a) * r);
            Prim(PrimitiveType.Cylinder, "Bark", pos + Vector3.up * h / 2, new Vector3(0.35f, h / 2, 0.35f));
            for (int k = 0; k < 3; k++)
                Prim(PrimitiveType.Sphere, "Leaf", pos + new Vector3(((float)rnd.NextDouble() - 0.5f) * 0.8f, h + k * 0.9f, ((float)rnd.NextDouble() - 0.5f) * 0.8f),
                    Vector3.one * (2.8f - k * 0.7f));
        }
        for (int i = 0; i < 30; i++)
        {
            float a = (float)(rnd.NextDouble() * Mathf.PI * 2), r = 2.5f + (float)rnd.NextDouble() * 25f;
            Prim(PrimitiveType.Sphere, "Stone", new Vector3(Mathf.Sin(a) * r, 0.15f, Mathf.Cos(a) * r),
                new Vector3(0.5f + (float)rnd.NextDouble(), 0.35f + (float)rnd.NextDouble() * 0.5f, 0.5f + (float)rnd.NextDouble()));
        }
        AddOrbiters(PrimitiveType.Sphere, 0.2f, "Red", "Gold", "Blue", "White");
    }

    public static void Animate(float t)
    {
        for (int i = 0; i < Orbiters.Count; i++)
        {
            if (Orbiters[i] == null) continue;
            float a = t * 0.5f + i * Mathf.PI * 2f / Orbiters.Count;
            Orbiters[i].position = new Vector3(Mathf.Sin(a) * 2.6f, 2.4f + 0.35f * Mathf.Sin(a * 3f + i), Mathf.Cos(a) * 2.6f);
            Orbiters[i].rotation = Quaternion.Euler(t * 40f, t * 25f + i * 30f, 0);
        }
    }
}
