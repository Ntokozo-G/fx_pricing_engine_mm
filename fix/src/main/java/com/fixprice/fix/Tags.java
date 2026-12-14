package com.fixprice.fix;

/** FIX tag numbers used by the platform. */
public final class Tags {
    private Tags() {}

    // Header and trailer
    public static final int BEGIN_STRING = 8;
    public static final int BODY_LENGTH = 9;
    public static final int MSG_TYPE = 35;
    public static final int SENDER_COMP_ID = 49;
    public static final int TARGET_COMP_ID = 56;
    public static final int MSG_SEQ_NUM = 34;
    public static final int SENDING_TIME = 52;
    public static final int POSS_DUP_FLAG = 43;
    public static final int ORIG_SENDING_TIME = 122;
    public static final int CHECKSUM = 10;

    // Session
    public static final int ENCRYPT_METHOD = 98;
    public static final int HEART_BT_INT = 108;
    public static final int TEST_REQ_ID = 112;
    public static final int BEGIN_SEQ_NO = 7;
    public static final int END_SEQ_NO = 16;
    public static final int NEW_SEQ_NO = 36;
    public static final int GAP_FILL_FLAG = 123;
    public static final int RESET_SEQ_NUM_FLAG = 141;
    public static final int TEXT = 58;

    // Market data
    public static final int SYMBOL = 55;
    public static final int MD_REQ_ID = 262;
    public static final int SUBSCRIPTION_REQUEST_TYPE = 263;
    public static final int MARKET_DEPTH = 264;
    public static final int NO_MD_ENTRY_TYPES = 267;
    public static final int NO_MD_ENTRIES = 268;
    public static final int MD_ENTRY_TYPE = 269;
    public static final int MD_ENTRY_PX = 270;
    public static final int MD_ENTRY_SIZE = 271;
    public static final int MD_ENTRY_ID = 278;
    public static final int NO_RELATED_SYM = 146;
    public static final int MD_REQ_REJ_REASON = 281;

    // Orders and executions
    public static final int CL_ORD_ID = 11;
    public static final int ORDER_ID = 37;
    public static final int ORIG_CL_ORD_ID = 41;
    public static final int EXEC_ID = 17;
    public static final int EXEC_TYPE = 150;
    public static final int ORD_STATUS = 39;
    public static final int SIDE = 54;
    public static final int ORDER_QTY = 38;
    public static final int ORD_TYPE = 40;
    public static final int PRICE = 44;
    public static final int STOP_PX = 99;
    public static final int TIME_IN_FORCE = 59;
    public static final int TRANSACT_TIME = 60;
    public static final int LAST_QTY = 32;
    public static final int LAST_PX = 31;
    public static final int CUM_QTY = 14;
    public static final int LEAVES_QTY = 151;
    public static final int AVG_PX = 6;
    public static final int ORD_REJ_REASON = 103;
    public static final int CXL_REJ_RESPONSE_TO = 434;
    public static final int CL_ORD_LINK_ID = 583;

    /** MsgType (35) values. */
    public static final class MsgType {
        private MsgType() {}
        public static final String HEARTBEAT = "0";
        public static final String TEST_REQUEST = "1";
        public static final String RESEND_REQUEST = "2";
        public static final String REJECT = "3";
        public static final String SEQUENCE_RESET = "4";
        public static final String LOGOUT = "5";
        public static final String EXECUTION_REPORT = "8";
        public static final String ORDER_CANCEL_REJECT = "9";
        public static final String LOGON = "A";
        public static final String NEW_ORDER_SINGLE = "D";
        public static final String ORDER_CANCEL_REQUEST = "F";
        public static final String ORDER_STATUS_REQUEST = "H";
        public static final String MARKET_DATA_REQUEST = "V";
        public static final String MARKET_DATA_SNAPSHOT = "W";
        public static final String MARKET_DATA_REQUEST_REJECT = "Y";

        public static boolean isAdmin(String t) {
            return switch (t) {
                case HEARTBEAT, TEST_REQUEST, RESEND_REQUEST, REJECT, SEQUENCE_RESET, LOGOUT, LOGON -> true;
                default -> false;
            };
        }
    }

    /** Side (54). */
    public static final String SIDE_BUY = "1";
    public static final String SIDE_SELL = "2";
}
