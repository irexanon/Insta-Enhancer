package me.arshman.igenhancer.utils.feature;

public class FeatureFlags {

    // Dev Options
    public static boolean isDevEnabled = false;

    // Ghost Mode
    public static boolean isGhostModeEnabled = false;
    public static boolean isGhostSeen = false;
    public static boolean isGhostTyping = false;
    public static boolean isGhostScreenshot = false;
    public static boolean isGhostViewOnce = false;
    public static boolean isGhostStory = false;
    public static boolean isGhostLive = false;
    public static boolean allowScreenshots = false;
    public static boolean keepEphemeralMessages = false;
    public static boolean permanentViewMode = false;
    public static boolean keepUnsentMessages = false;

    // Auto-clear cache
    public static boolean autoClearCache = false;
    public static int autoClearCacheSizeMb = 100;

    // Remove Meta AI (#179)
    public static boolean removeMetaAI = false;

    // Lock DMs (#182) — passcode stored as salted SHA-256 hash (never plaintext)
    public static boolean lockDirectMessages = false;
    public static String lockDirectPasscode = "";
    public static String lockDirectSalt = ""; // per-install random salt; "" = legacy unsalted
    public static boolean lockDirectAlways = false; // re-lock whenever leaving the inbox (not just on app close)
    public static boolean lockWholeApp = false; // lock the ENTIRE app on launch/return (same passcode as Lock DMs)
    public static boolean lockUseFingerprint = true; // offer biometric unlock when the device has one enrolled
    public static boolean hideSpecificChats = false; // hide chosen DM threads from the inbox (per-thread)

    // Which ghost mode features the quick toggle will control
    public static boolean quickToggleSeen = false;
    public static boolean quickToggleTyping = false;
    public static boolean quickToggleScreenshot = false;
    public static boolean quickToggleViewOnce = false;
    public static boolean quickToggleStory = false;
    public static boolean quickToggleLive = false;
    public static boolean quickToggleEphemeral = false;
    public static boolean quickTogglePermanentView = false;
    public static boolean quickToggleAllowScreenshots = false;


    // Distraction Free
    public static boolean isExtremeMode = false; // Extreme Mode
    public static boolean isDistractionFree = false;
    public static boolean disableStories = false;
    public static boolean disableFeed = false;
    public static boolean disableReels = false;
    public static boolean disableReelsExceptDM = false;
    public static boolean disableExplore = false;
    public static boolean disableComments = false;

    // Ads and Analytics
    public static boolean isAdBlockEnabled = false;
    public static boolean isAnalyticsBlocked = false;
    public static boolean disableTrackingLinks = false;

    // Misc Options
    public static boolean isMiscEnabled = false;
    public static boolean disableStoryFlipping = false;
    public static boolean disableVideoAutoPlay = false;
    public static boolean spoofLastSeen = false;
    public static boolean showFollowerToast = false;
    public static boolean showFeatureToasts = false;
    public static boolean disableRepost = false;


    public static boolean enableStoryMentions = false;
    public static boolean disableDiscoverPeople = false;
    public static boolean removeBuildExpiredPopup = false;
    public static boolean enableCopyComment = false;
    public static boolean enableCaptionCopy = false;
    public static boolean disableDoubleTapLike = false;
    public static boolean enablePhotoZoom = false;

    // Location Spoof
    public static boolean spoofLocation = false;
    public static double spoofLat = 0.0;
    public static double spoofLng = 0.0;

    // Video Quality (0 = auto/off, else desired height in px, or Integer.MAX_VALUE for max available)
    public static int forceReelQuality = 0;

    // Custom Theme (themePresetId: 0 = custom palette from themePaletteJson, else a built-in preset id)
    public static boolean customThemeEnabled = false;
    public static int themePresetId = 1;
    public static String themePaletteJson = "";

    // Clean Feed
    public static boolean hideSuggestionsInFeed = false;
    public static boolean hideThreadsSuggestions = false;
    public static boolean hidePaidPartnerships = false;

    // Downloader
    public static boolean enablePostDownload = false;
    public static boolean enableStoryDownload = false;
    public static boolean enableReelDownload = false;
    public static boolean enableProfileDownload = false;
    public static boolean downloaderUsernameFolder = false;
    public static boolean downloaderAddTimestamp = false;
    public static boolean copyMediaLink = false;      // #117 — inject "Copy Media Link" (direct CDN url) into the post ⋮ menu
    public static boolean saveInstants = false;        // #184 — long-press a received Instant (quicksnap) to save it
    public static boolean uploadInstants = false;      // #199 — send an Instant from gallery (bitmap-swap into quicksnap send)
    public static boolean cacheStories = false;        // cache viewed stories locally for 24h (survive expiry/deletion)
    public static boolean customFontEnabled = false;   // replace IG's UI text font with a user .ttf/.otf
    public static String  customFontPath = "";         // path to the user-picked font in the module's filesDir
    public static boolean customEmojiEnabled = false;  // replace IG's emoji font (needs an EmojiCompat-format .ttf)
    public static String  customEmojiPath = "";        // path to the user-picked EmojiCompat emoji font
    public static String  downloaderCustomPath = "";   // human-readable display path
    public static String  downloaderCustomUri  = "";   // SAF tree URI string for actual writes

    // =========================================================================
    // HOLLOWIFY PARITY FEATURES (23 Native Features)
    // =========================================================================
    public static boolean markTextsSeenAfterReply = false;
    public static boolean storyInteractionSendsSeen = false;
    public static boolean hideVoiceMessageSeen = false;
    public static boolean preventDmMessageListAutoscroll = false;
    public static boolean enableHighQualityStoryUpload = false;
    public static boolean storiesStartWithSound = false;
    public static boolean enableStoryTrayLongPressActions = false;
    public static boolean changeLikeReactions = false;
    public static String  likeReactionAnimation = "ARES_LIKE_ACTIVATION";
    public static boolean customizeStoryRingSize = false;
    public static String  storyRingSizePreset = "default";
    public static boolean improveImageViewing = false;
    public static boolean enableShareSheetEmojiShortcuts = false;
    public static boolean disableGroupCreationFromShareSheet = false;
    public static boolean replaceShareLinkDomain = false;
    public static String  customShareDomain = "kkinstagram.com";
    public static boolean openLinksExternally = false;
    public static boolean doNotSaveRecentSearches = false;
    public static boolean enableNavigationTabCustomization = false;
    public static String  navigationVisibleTabs = "home,search,reels,create,direct,profile";
    public static boolean removeEmptyBottomSpace = false;
    public static boolean enableCustomDateFormat = false;
    public static String  customDateFormat = "yyyy-MM-dd HH:mm";
    public static boolean captureUiElementIdsEnabled = false;
    public static String  hiddenUiElementIds = "";
    public static boolean hideSuggestionsInDm = false;
    public static boolean enableActivityHistory = false;
    public static boolean enableCopyBio = false;
    public static boolean disableAv1Decoder = false;

    // =========================================================================
    // HOLLOWIFY v1.0.4-ig-v457 EXTENSIONS (17 Native Features & Configs)
    // =========================================================================
    public static boolean enableUnlimitedReplays = false;
    public static String  dmMarkSeenControlMode = "eye"; // "eye" | "hold_gallery"
    public static boolean hideSuggestedForYouInFeed = false;
    public static boolean feedVideosStartWithSound = false;
    public static boolean localInstagramPlus = false;
    public static boolean restoreOldPostReelContextMenu = false;
    public static boolean sendCustomEmojiReactionsToStory = false;
    public static boolean enableConfirmRefresh = false;
    public static String  confirmRefreshScope = "both"; // "feed" | "reels" | "both"
    public static boolean stripShareTrackingParameters = false;
    public static boolean moreOptionsOnPost = false;
    public static String  navigationTabOrder = "home,search,reels,create,direct,profile";
    public static String  navigationDefaultTab = "home";
    public static boolean customDateFormatFeed = true;
    public static boolean customDateFormatComments = true;
    public static boolean customDateFormatReels = true;
    public static boolean customDateFormatStories = true;
    public static boolean customDateFormatDirect = true;
    public static boolean enableDmContextMenuOptions = false;
    public static boolean enableReelThumbnailDownload = false;
    public static boolean enableStoryMarkSeenButton = false;
    public static boolean enableStoryRepostButton = false;
    public static boolean enableDmAnyFileUpload = false;
    public static String  reelDownloadControlMode = "menu"; // "menu" | "like_long_press" | "both"

    // =========================================================================
    // HUSHGRAM SUITE (14 Native IG v457 Features)
    // =========================================================================
    public static boolean hushHidePlusUpsells = false;
    public static boolean hushChatPreview = false;
    public static boolean hushShowFollowsYou = false;
    public static boolean hushVoiceDownload = false;
    public static boolean hushCommentMediaSave = false;
    public static boolean hushVideoSeekbarsAndControls = false;
    public static boolean hushBackgroundPlay = false;
    public static boolean hushConfirmActions = false;
    public static boolean hushCallBlocker = false;
    public static boolean hushPureBlackAmoled = false;
    public static boolean hushHideSeenReels = false;
    public static boolean hushKeepStoryViewers = false;
    public static boolean hushLoopStories = false;
    public static boolean hushStripPhotoExifLocation = false;

    // =========================================================================
    // REX NATIVE SUITE (28 Native Features)
    // =========================================================================
    public static boolean rexMassUnsendAll = false;
    public static boolean rexAutoUnsendAfterSeen = false;
    public static int     rexAutoUnsendAfterSeenSec = 30;
    public static boolean rexAutoUnsendOnExit = false;
    public static boolean rexDmEditHistoryViewer = false;
    public static boolean rexVoiceNoteAudioFileUpload = false;
    public static boolean rexTrueInvisiblePresence = false;
    public static boolean rexPerChatGhostRules = false;
    public static boolean rexAutoSendSilently = false;
    public static boolean rexBypassDmNudityBlur = false;
    public static boolean rexLocalPinsAndChatExporter = false;
    public static boolean rexScheduledDmMessages = false;
    public static boolean rexGhostFriendMap = false;
    public static boolean rexMultiLineStyledNotes = false;
    public static boolean rexHideInboxNotesTray = false;
    public static boolean rexStoryReactionVoteGuard = false;
    public static boolean rexStoryExactTimestampHud = false;
    public static boolean rexBatchDownloadStoryReel = false;
    public static boolean rexUnlock1440p60FpsUpload = false;
    public static boolean rexBoostVideoUploadBitrate = false;
    public static boolean rexDisableHdrFlashbang = false;
    public static boolean rexNativePipReelsLive = false;
    public static boolean rexStandaloneAudioDownloader = false;
    public static boolean rexOneTapProfileXrayCard = false;
    public static boolean rexHardwareBiometricDeepLinkGuard = false;
    public static boolean rexStealthPanicDecoyMode = false;
    public static boolean rexLiveTrafficInspector = false;
    public static boolean rexSmartAntiBanCircuitBreaker = false;
    public static boolean rexDisableRageShakeBugPopup = false;
    public static boolean rexSmartMobileDataPrefetchBlocker = false;

    private static final java.util.Map<String, Object> DEFAULT_VALUES = new java.util.LinkedHashMap<>();

    static {
        try {
            for (java.lang.reflect.Field field : FeatureFlags.class.getDeclaredFields()) {
                int mod = field.getModifiers();
                if (!java.lang.reflect.Modifier.isPublic(mod)
                        || !java.lang.reflect.Modifier.isStatic(mod)
                        || java.lang.reflect.Modifier.isFinal(mod)) {
                    continue;
                }
                DEFAULT_VALUES.put(field.getName(), field.get(null));
            }
        } catch (Throwable ignored) {}
    }

    /** Returns an unmodifiable snapshot of every public non-final FeatureFlags default value. */
    public static java.util.Map<String, Object> getDefaultValuesSnapshot() {
        return java.util.Collections.unmodifiableMap(DEFAULT_VALUES);
    }

    /** Restores every FeatureFlag (booleans, ints, floats, doubles, Strings) to its exact initial default. */
    public static void resetAllToDefaults() {
        try {
            for (java.lang.reflect.Field field : FeatureFlags.class.getDeclaredFields()) {
                int mod = field.getModifiers();
                if (!java.lang.reflect.Modifier.isPublic(mod)
                        || !java.lang.reflect.Modifier.isStatic(mod)
                        || java.lang.reflect.Modifier.isFinal(mod)) {
                    continue;
                }
                if (DEFAULT_VALUES.containsKey(field.getName())) {
                    field.set(null, DEFAULT_VALUES.get(field.getName()));
                }
            }
        } catch (Throwable ignored) {}
    }
}
