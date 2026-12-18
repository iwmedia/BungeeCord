package net.md_5.bungee.protocol;

import static org.junit.jupiter.api.Assertions.*;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.hover.content.Text;
import net.md_5.bungee.nbt.Tag;
import net.md_5.bungee.nbt.TypedTag;
import net.md_5.bungee.nbt.type.ByteArrayTag;
import net.md_5.bungee.nbt.type.ByteTag;
import net.md_5.bungee.nbt.type.CompoundTag;
import net.md_5.bungee.nbt.type.DoubleTag;
import net.md_5.bungee.nbt.type.FloatTag;
import net.md_5.bungee.nbt.type.IntArrayTag;
import net.md_5.bungee.nbt.type.IntTag;
import net.md_5.bungee.nbt.type.ListTag;
import net.md_5.bungee.nbt.type.LongArrayTag;
import net.md_5.bungee.nbt.type.LongTag;
import net.md_5.bungee.nbt.type.ShortTag;
import net.md_5.bungee.nbt.type.StringTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class ComponentCacheTest
{

    private static BaseComponent createComponent(String text)
    {
        TextComponent component = new TextComponent( text );
        component.setColor( ChatColor.of( "#123456" ) );
        component.setHoverEvent( new HoverEvent( HoverEvent.Action.SHOW_TEXT, new Text( new TextComponent( "hover" ) ) ) );
        component.addExtra( new TextComponent( " extra" ) );
        return component;
    }

    private static byte[] write(BaseComponent component, int protocolVersion)
    {
        ByteBuf buf = Unpooled.buffer();
        DefinedPacket.writeBaseComponent( component, buf, protocolVersion );
        return ByteBufUtil.getBytes( buf );
    }

    private static BaseComponent read(byte[] encoded, int protocolVersion)
    {
        ByteBuf buf = Unpooled.wrappedBuffer( encoded, new byte[]
        {
            42
        } );
        BaseComponent component = DefinedPacket.readBaseComponent( buf, protocolVersion );
        assertEquals( 42, buf.readByte(), "decoder must consume exactly the component" );
        assertFalse( buf.isReadable() );
        return component;
    }

    @ParameterizedTest
    @ValueSource(ints = { ProtocolConstants.MINECRAFT_1_8, ProtocolConstants.MINECRAFT_1_20_3, ProtocolConstants.MINECRAFT_26_1 })
    public void testEncode(int protocolVersion)
    {
        BaseComponent component = createComponent( "encode " + protocolVersion );
        byte[] first = write( component, protocolVersion );

        ByteBuf buf = Unpooled.buffer();
        assertTrue( ComponentCache.writeEncoded( protocolVersion, component, buf ) );
        assertArrayEquals( first, ByteBufUtil.getBytes( buf ) );
        assertArrayEquals( first, write( createComponent( "encode " + protocolVersion ), protocolVersion ) );
    }

    @ParameterizedTest
    @ValueSource(ints = { ProtocolConstants.MINECRAFT_1_8, ProtocolConstants.MINECRAFT_1_20_3, ProtocolConstants.MINECRAFT_26_1 })
    public void testDecode(int protocolVersion)
    {
        byte[] encoded = write( createComponent( "decode " + protocolVersion ), protocolVersion );
        BaseComponent first = read( encoded, protocolVersion );

        ByteBuf buf = Unpooled.wrappedBuffer( encoded );
        int length = ( protocolVersion >= ProtocolConstants.MINECRAFT_1_20_3 ) ? ComponentCache.tagLength( buf ) : ComponentCache.stringLength( buf, Short.MAX_VALUE );
        assertEquals( encoded.length, length );
        assertNotNull( ComponentCache.getDecoded( protocolVersion, buf, length ) );
        assertFalse( buf.isReadable() );

        BaseComponent second = read( encoded, protocolVersion );
        assertEquals( first, second );
        assertNotSame( first, second );
    }

    @ParameterizedTest
    @ValueSource(ints = { ProtocolConstants.MINECRAFT_1_8, ProtocolConstants.MINECRAFT_1_20_3, ProtocolConstants.MINECRAFT_26_1 })
    public void testEncodeMutation(int protocolVersion)
    {
        TextComponent component = new TextComponent( "mutation before " + protocolVersion );
        byte[] before = write( component, protocolVersion );

        component.setText( "mutation after " + protocolVersion );
        byte[] after = write( component, protocolVersion );

        assertFalse( Arrays.equals( before, after ) );
        assertArrayEquals( before, write( new TextComponent( "mutation before " + protocolVersion ), protocolVersion ) );
        assertEquals( component.getText(), ( (TextComponent) read( after, protocolVersion ) ).getText() );
    }

    @ParameterizedTest
    @ValueSource(ints = { ProtocolConstants.MINECRAFT_1_8, ProtocolConstants.MINECRAFT_1_20_3, ProtocolConstants.MINECRAFT_26_1 })
    public void testDecodeMutation(int protocolVersion)
    {
        String text = "decode mutation " + protocolVersion;
        byte[] encoded = write( new TextComponent( text ), protocolVersion );

        ( (TextComponent) read( encoded, protocolVersion ) ).setText( "miss" );
        ( (TextComponent) read( encoded, protocolVersion ) ).setText( "hit" );
        assertEquals( text, ( (TextComponent) read( encoded, protocolVersion ) ).getText() );
    }

    @ParameterizedTest
    @ValueSource(ints = { ProtocolConstants.MINECRAFT_1_8, ProtocolConstants.MINECRAFT_1_20_3, ProtocolConstants.MINECRAFT_26_1 })
    public void testNull(int protocolVersion)
    {
        assertArrayEquals( write( null, protocolVersion ), write( null, protocolVersion ) );
    }

    @Test
    public void testUnsupportedVersion()
    {
        BaseComponent component = createComponent( "unsupported" );
        write( component, -1 );

        assertFalse( ComponentCache.writeEncoded( -1, component, Unpooled.buffer() ) );
    }

    @Test
    public void testStringLimit()
    {
        int protocolVersion = ProtocolConstants.MINECRAFT_1_8;
        char[] text = new char[ 1000 ];
        Arrays.fill( text, 'a' );
        byte[] encoded = write( new TextComponent( new String( text ) ), protocolVersion );

        assertNotNull( DefinedPacket.readBaseComponent( Unpooled.wrappedBuffer( encoded ), 262144, protocolVersion ) );
        assertThrows( OverflowPacketException.class, () -> DefinedPacket.readBaseComponent( Unpooled.wrappedBuffer( encoded ), 100, protocolVersion ) );
    }

    @Test
    public void testStringLength()
    {
        ByteBuf buf = Unpooled.buffer();
        DefinedPacket.writeString( "hello", buf );
        byte[] encoded = ByteBufUtil.getBytes( buf );
        buf.writeByte( 1 );

        assertEquals( encoded.length, ComponentCache.stringLength( buf, 5 ) );
        assertEquals( -1, ComponentCache.stringLength( buf, 4 ) );
        assertEquals( 0, buf.readerIndex() );
        for ( int i = 0; i < encoded.length; i++ )
        {
            assertEquals( -1, ComponentCache.stringLength( Unpooled.wrappedBuffer( encoded, 0, i ), 5 ) );
        }
    }

    @Test
    public void testTagLength() throws IOException
    {
        Map<String, TypedTag> nested = new LinkedHashMap<>();
        nested.put( "string", new StringTag( "nested" ) );

        ArrayList<TypedTag> compounds = new ArrayList<>();
        compounds.add( new CompoundTag( nested ) );
        compounds.add( new CompoundTag( new LinkedHashMap<>() ) );

        Map<String, TypedTag> map = new LinkedHashMap<>();
        map.put( "byte", new ByteTag( (byte) 1 ) );
        map.put( "short", new ShortTag( (short) 2 ) );
        map.put( "int", new IntTag( 3 ) );
        map.put( "long", new LongTag( 4 ) );
        map.put( "float", new FloatTag( 5 ) );
        map.put( "double", new DoubleTag( 6 ) );
        map.put( "bytes", new ByteArrayTag( new byte[]
        {
            7, 8
        } ) );
        map.put( "ints", new IntArrayTag( new int[]
        {
            9, 10
        } ) );
        map.put( "longs", new LongArrayTag( new long[]
        {
            11, 12
        } ) );
        map.put( "list", new ListTag( compounds, Tag.COMPOUND ) );
        map.put( "empty", new ListTag( new ArrayList<>(), Tag.END ) );
        map.put( "compound", new CompoundTag( nested ) );

        byte[] encoded = Tag.toByteArray( new CompoundTag( map ) );
        ByteBuf buf = Unpooled.wrappedBuffer( encoded, new byte[]
        {
            1, 2, 3
        } );

        assertEquals( encoded.length, ComponentCache.tagLength( buf ) );
        assertEquals( 0, buf.readerIndex() );
        for ( int i = 0; i < encoded.length; i++ )
        {
            assertEquals( -1, ComponentCache.tagLength( Unpooled.wrappedBuffer( encoded, 0, i ) ) );
        }
    }

    @Test
    public void testTagLengthInvalid()
    {
        assertEquals( -1, ComponentCache.tagLength( Unpooled.wrappedBuffer( new byte[]
        {
            Tag.END
        } ) ) );
        assertEquals( -1, ComponentCache.tagLength( Unpooled.wrappedBuffer( new byte[]
        {
            Tag.LIST, Tag.END, 0, 0, 0, 1
        } ) ) );
        assertEquals( -1, ComponentCache.tagLength( Unpooled.wrappedBuffer( new byte[]
        {
            Tag.INT_ARRAY, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF
        } ) ) );

        ByteBuf deep = Unpooled.buffer();
        deep.writeByte( Tag.LIST );
        for ( int i = 0; i < 10000; i++ )
        {
            deep.writeByte( Tag.LIST );
            deep.writeInt( 1 );
        }
        deep.writeByte( Tag.END );
        deep.writeInt( 0 );
        assertEquals( -1, ComponentCache.tagLength( deep ) );
    }
}
