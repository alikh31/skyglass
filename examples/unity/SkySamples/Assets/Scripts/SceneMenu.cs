using UnityEngine;
using UnityEngine.Rendering;

/// The scene menu inside the 3D view: a row of labelled tiles floating in front of the viewer. Tiles are named
/// "Menu:<scene number>" and have colliders, so a pointer click finds them with a ray cast.
public static class SceneMenu
{
    /// Scene files in the build, and their names on the tiles.
    public static readonly string[] Files = { "SampleScene", "Island", "Glacier", "Pool", "Cave", "Environment" };
    public static readonly string[] Names = { "HDRP ROOMS", "ISLAND", "GLACIER", "POOL", "CAVE", "SKY" };
    static GameObject root;
    static readonly Color32[] Colors = {
        new Color32(255, 190, 90, 255), new Color32(255, 140, 90, 255), new Color32(255, 80, 220, 255),
        new Color32(130, 190, 255, 255), new Color32(120, 255, 130, 255), new Color32(255, 240, 120, 255) };
    const string Font =
        "A0111010001100011111110001100011000100000" + "B1111010001100011111010001100011111000000" + "C0111010001100001000010000100010111000000" +
        "D1111010001100011000110001100011111000000" + "E1111110000100001111010000100001111100000" + "F1111110000100001111010000100001000000000" +
        "G0111010001100001011110001100010111100000" + "H1000110001100011111110001100011000100000" + "I0111000100001000010000100001000111000000" +
        "J0011100010000100001000010100100110000000" + "K1000110010101001100010100100101000100000" + "L1000010000100001000010000100001111100000" +
        "M1000111011101011010110001100011000100000" + "N1000111001101011001110001100011000100000" + "O0111010001100011000110001100010111000000" +
        "P1111010001100011111010000100001000000000" + "Q0111010001100011000110101100100110100000" + "R1111010001100011111010100100101000100000" +
        "S0111110000100000111000001000011111000000" + "T1111100100001000010000100001000010000000" + "U1000110001100011000110001100010111000000" +
        "V1000110001100011000110001010100010000000" + "W1000110001100011010110101110111000100000" + "X1000110001010100010001010100011000100000" +
        "Y1000110001010100010000100001000010000000" + "Z1111100001000100010001000100001111100000";

    public static bool Visible => root != null;

    /// Shows the tiles around the viewer, centred on a heading (degrees about the up axis), a little below eye level.
    public static void Show(Vector3 eye, float headingDeg, int current)
    {
        Hide();
        root = new GameObject("Menu");
        var mat = Resources.Load<Material>("Mats/Label");
        int n = Names.Length;
        for (int i = 0; i < n; i++)
        {
            float a = (headingDeg + (i - (n - 1) / 2f) * 12.5f) * Mathf.Deg2Rad, p = -6f * Mathf.Deg2Rad;
            var dir = new Vector3(Mathf.Cos(p) * Mathf.Sin(a), Mathf.Sin(p), Mathf.Cos(p) * Mathf.Cos(a));
            var tile = GameObject.CreatePrimitive(PrimitiveType.Quad);
            tile.name = "Menu:" + (i + 1);
            tile.transform.SetParent(root.transform, false);
            tile.transform.SetPositionAndRotation(eye + dir * 2.2f, Quaternion.LookRotation(dir));
            tile.transform.localScale = new Vector3(0.44f, 0.165f, 1f);
            var m = new Material(mat);
            m.SetTexture("_EmissiveColorMap", Label(Names[i], Colors[i % Colors.Length], i + 1 == current));
            var r = tile.GetComponent<Renderer>();
            r.sharedMaterial = m;
            r.shadowCastingMode = ShadowCastingMode.Off;
        }
    }

    public static void Hide()
    {
        if (root != null) Object.Destroy(root);
        root = null;
    }

    static Texture2D Label(string text, Color32 color, bool selected)
    {
        const int W = 256, H = 96;
        var px = new Color32[W * H];
        var back = selected ? new Color32((byte)(color.r / 4), (byte)(color.g / 4), (byte)(color.b / 4), 255) : new Color32(6, 8, 10, 255);
        for (int i = 0; i < px.Length; i++) px[i] = back;
        for (int x = 0; x < W; x++)
            for (int t = 0; t < 4; t++) { px[t * W + x] = color; px[(H - 1 - t) * W + x] = color; }
        for (int y = 0; y < H; y++)
            for (int t = 0; t < 4; t++) { px[y * W + t] = color; px[y * W + W - 1 - t] = color; }
        int s = Mathf.Min(6, (W - 28) / (text.Length * 6));
        int x0 = (W - (text.Length * 6 - 1) * s) / 2, y0 = (H - 7 * s) / 2;
        for (int c = 0; c < text.Length; c++)
        {
            int g = Font.IndexOf(text[c]);
            if (text[c] == ' ' || g < 0 || g % 41 != 0) continue;
            for (int row = 0; row < 7; row++)
                for (int col = 0; col < 5; col++)
                {
                    if (Font[g + 1 + row * 5 + col] != '1') continue;
                    for (int dy = 0; dy < s; dy++)
                        for (int dx = 0; dx < s; dx++)
                            px[(H - 1 - (y0 + row * s + dy)) * W + x0 + (c * 6 + col) * s + dx] = Color.white;
                }
        }
        var tex = new Texture2D(W, H, TextureFormat.RGBA32, false);
        tex.SetPixels32(px);
        tex.Apply();
        return tex;
    }
}
