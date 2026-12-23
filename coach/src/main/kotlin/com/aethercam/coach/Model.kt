package com.aethercam.coach

/** A point in the upright portrait frame: x right, y down, both 0..1. */
data class Point(val x: Float, val y: Float)

data class Landmark(val point: Point, val visibility: Float = 1f)

enum class Joint(val key: String, val mediaPipeIndex: Int) {
    NOSE("nose", 0),
    LEFT_SHOULDER("left_shoulder", 11),
    RIGHT_SHOULDER("right_shoulder", 12),
    LEFT_ELBOW("left_elbow", 13),
    RIGHT_ELBOW("right_elbow", 14),
    LEFT_WRIST("left_wrist", 15),
    RIGHT_WRIST("right_wrist", 16),
    LEFT_HIP("left_hip", 23),
    RIGHT_HIP("right_hip", 24),
    LEFT_KNEE("left_knee", 25),
    RIGHT_KNEE("right_knee", 26),
    LEFT_ANKLE("left_ankle", 27),
    RIGHT_ANKLE("right_ankle", 28),
}

enum class Scene(val key: String, val label: String) {
    CAFE("cafe", "Cafe"),
    BEACH("beach", "Beach"),
    STREET("street", "Street"),
    MONUMENT("monument", "Monument"),
    INDOOR("indoor", "Indoor"),
}

data class PoseTemplate(
    val id: String,
    val name: String,
    val cue: String,
    val scenes: Set<Scene>,
    val seated: Boolean,
    val landmarks: Map<Joint, Point>,
)

/** Mean brightness, 0..255, of the face and of the frame around it. */
data class Lighting(val face: Float, val surround: Float, val clippedFraction: Float)

/** Device attitude. [roll] is the horizon error, [pitch] is forward or back tilt, in degrees. */
data class Attitude(val roll: Float, val pitch: Float)

/** Everything the coach looks at for one analysed frame. */
data class FrameInfo(
    val timestampMillis: Long,
    val attitude: Attitude?,
    /** RMS angular speed in radians per second over the last half second. */
    val shake: Float?,
    val body: Map<Joint, Landmark>?,
    val lighting: Lighting?,
)

enum class CoachState { ADJUST, NEARLY, HOLD }

/** Ordered by priority: the first problem present is the one shown. */
enum class Issue(val hint: String) {
    SHAKY("Phone sthir rakho"),
    TILTED_LEFT("Phone thoda right ghumao"),
    TILTED_RIGHT("Phone thoda left ghumao"),
    PITCHED("Phone seedha rakho"),
    NO_PERSON("Insaan ko frame mein lao"),
    HEAD_CUT("Sar ke upar jagah chhodo"),
    FEET_CUT("Pair dikhao, ya jaangh tak lo"),
    JOINT_CUT("Ghutne ya takhne pe mat kaato"),
    TOO_MUCH_HEADROOM("Phone thoda neeche jhukao"),
    TOO_FAR("Paas aao"),
    OFF_THIRDS("Insaan ko thoda side mein rakho"),
    BACKLIT("Chehra dark hai, roshni ki taraf ghumo"),
    FACE_BLOWN("Chehre pe tez roshni hai, chhaon mein aao"),
    POSE_MISMATCH("Outline jaisa pose banao"),
}

data class Advice(
    val state: CoachState,
    val hint: String,
    val issue: Issue?,
    val poseScore: Float?,
)
