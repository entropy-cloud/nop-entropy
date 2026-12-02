package com.example.stream.reg5;

import java.io.Serializable;

/**
 * Test fixture for {@code TestAr5a1MessageQueueDeserFilter}: a serializable
 * class deliberately OUTSIDE every allow-list prefix (not io.nop.*, not a JDK
 * basics package) — exactly the shape the message-queue JEP 290 verdict must
 * reject.
 */
public class ForeignGadgetPayload implements Serializable {
    private static final long serialVersionUID = 1L;
    public String value = "gadget";
}
