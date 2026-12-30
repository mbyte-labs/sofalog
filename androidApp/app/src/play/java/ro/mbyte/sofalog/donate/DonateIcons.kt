package ro.mbyte.sofalog.donate

import androidx.compose.ui.graphics.vector.ImageVector

/*
 * The glyphs only the "Buy me a coffee" page uses, as 24×24 vectors built from Material's path
 * data like `DetailIcons` — the app carries no icon library. Drawn black and tinted by the caller.
 */
internal object DonateIcons {
    /** Material's outlined "local cafe": the filled cup's quieter twin. */
    val CupOutline: ImageVector by lazy { donateGlyph("CupOutline", "M16,5v8c0,1.1 -0.9,2 -2,2H8c-1.1,0 -2,-0.9 -2,-2V5h10M20,3H4v10c0,2.21 1.79,4 4,4h6c2.21,0 4,-1.79 4,-4v-3h2c1.11,0 2,-0.89 2,-2V5c0,-1.11 -0.89,-2 -2,-2zM18,8V5h2v3h-2zM20,19H4v2h16v-2z") }

    /** Material's "emoji food beverage": a café cup with a tag. */
    val CafeCup: ImageVector by lazy { donateGlyph("CafeCup", "M20,3H9v2.4l1.81,1.45C10.93,6.94 11,7.09 11,7.24v4.26c0,0.28 -0.22,0.5 -0.5,0.5h-4C6.22,12 6,11.78 6,11.5V7.24c0,-0.15 0.07,-0.3 0.19,-0.39L8,5.4V3H4v10c0,2.21 1.79,4 4,4h6c2.21,0 4,-1.79 4,-4v-3h2c1.11,0 2,-0.9 2,-2V5C22,3.89 21.11,3 20,3zM20,8h-2V5h2V8zM4,19h16v2H4z") }

    /** Material's "bakery dining": a croissant. */
    val Croissant: ImageVector by lazy { donateGlyph("Croissant", "M19.28,16.34C18.07,15.45 17.46,15 17.46,15s0.32,-0.59 0.96,-1.78c0.38,-0.59 1.22,-0.59 1.6,0l0.81,1.26c0.19,0.3 0.21,0.68 0.06,1l-0.22,0.47C20.42,16.49 19.76,16.67 19.28,16.34zM4.72,16.34c-0.48,0.33 -1.13,0.15 -1.39,-0.38L3.1,15.49c-0.15,-0.32 -0.13,-0.7 0.06,-1l0.81,-1.26c0.38,-0.59 1.22,-0.59 1.6,0C6.22,14.41 6.54,15 6.54,15S5.93,15.45 4.72,16.34zM15.36,9.37c0.09,-0.68 0.73,-1.06 1.27,-0.75l1.59,0.9c0.46,0.26 0.63,0.91 0.36,1.41L16.5,15h-1.8L15.36,9.37zM8.63,9.37L9.3,15H7.5l-2.09,-4.08c-0.27,-0.5 -0.1,-1.15 0.36,-1.41l1.59,-0.9C7.89,8.31 8.54,8.69 8.63,9.37zM13.8,15h-3.6L9.46,8.12C9.39,7.53 9.81,7 10.34,7h3.3c0.53,0 0.94,0.53 0.88,1.12L13.8,15z") }

    val Hourglass: ImageVector by lazy { donateGlyph("Hourglass", "M6,2v6h0.01L6,8.01 10,12l-4,4 0.01,0.01H6V22h12v-5.99h-0.01L18,16l-4,-4 4,-3.99 -0.01,-0.01H18V2H6zM16,16.5V20H8v-3.5l4,-4 4,4zM12,11.5l-4,-4V4h8v3.5l-4,4z") }
    val CheckCircle: ImageVector by lazy { donateGlyph("CheckCircle", "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM10,17l-5,-5 1.41,-1.41L10,14.17l7.59,-7.59L19,8l-9,9z") }
}
