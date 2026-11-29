/*
  Copyright 2010-2023 BusinessCode GmbH, Germany

  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

  http://www.apache.org/licenses/LICENSE-2.0

  Unless required by applicable law or agreed to in writing, software
  distributed under the License is distributed on an "AS IS" BASIS,
  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  See the License for the specific language governing permissions and
  limitations under the License.
*/
"use strict";
/**
 * @namespace bcdui.i18n
 */
bcdui.i18n = Object.assign(bcdui.i18n, 
/** @lends bcdui.i18n */
{
  /**
   * A magic i18n token, which can prefix a string literal to tag it as an i18n-key rather than plain-text.
   * This is an incubating feature only.
   */
  TAG: "\uE0FF",

  /**
   * default model name
   * @private
   */
  _modelDefaultName:"bcdI18nModel",

  /**
   * URL to i18n endpoint providing i18n catalog xml
   * @private
   */
  _messagesXmlURL: bcdui.config.libPath + "servletsSessionCached/I18nServlet",

  /**
   * checks if given string is a key
   * 
   * @returns {boolean} true if given str is an i18n-key (starts with bcdui.i18n.TAG)
   * @private
   */
  isI18nKey : function(str){
    return str?str.charAt(0)==bcdui.i18n.TAG:false;
  },

  /**
   * initializes i18n module
   * @param {Object} args
   * @param  args.modelId        - ID of i18n model
   * @param  args.initTranslate  - immediately translation the whole HTML documents after loading, default true
   * @private
   */
  _initializeI18nModul:function(args){
    if(!args) args={};

    //array of functions to execute within _onTranslatorInitializedCb();
    this._onTranslatorInitFuncs = [];

    this.initTranslate = args.initTranslate == null ? true : !!args.initTranslate;

    if(!args.modelId){
      args.modelId = this._modelDefaultName;
      bcdui.wkModels = bcdui.wkModels || {};
      bcdui.wkModels.bcdI18nModel = new bcdui.core.SimpleModel({
        id  : args.modelId,
        url : this._messagesXmlURL + "/" + bcdui.config.i18n.lang + "?sessionHash=" + bcdui.config.sessionHash
      });
    } else {
      if(args.modelId !== this._modelDefaultName){
        if(bcdui.config.isDebug)
          return new Error("the i18n model must be called:" + this._modelDefaultName);
        else
          bcdui.log.warn("the i18n model must be called:" + this._modelDefaultName);
      }
    }

    // load message catalog and the htmlTranslator
    if( this.initTranslate ) {
      bcdui.wkModels.bcdI18nModel.onceReady(()=>{
        bcdui.core.ready(
            function(){
              // translates the title (if translation provided)
              (()=>{
                const titleEl = jQuery("head title");
                if(titleEl.attr("bcdtranslate")){
                  bcdui.i18n.syncTranslateHTMLElement({ elementOrId:titleEl[0] });
                  document.title = titleEl.text();
                }
              })();
              // translates the document.body
              bcdui.i18n.translateHTMLElement();
            }
        );
      });
    }

    bcdui.wkModels.bcdI18nModel.execute();
  },

  /**
   * @private
   */
  _getHtmlTranslator : function(){
    if(!this.htmlTranslator) {
      var i18nModel = bcdui.factory.objectRegistry.getObject(this._modelDefaultName);

      var createFunc = function(){
        if(!this.htmlTranslator){
          this.htmlTranslator = new bcdui.i18n.HTMLTranslator({catalog:new bcdui.i18n.MessageCatalog({document:i18nModel.getData()})});
          this._onTranslatorInitializedCb();
        }
      }.bind(this);

      // defer only in case the model is not ready yet
      if(!i18nModel.isReady()){
        i18nModel.onceReady(createFunc);
        return null;
      } else {
        createFunc();
      }
    }
    return this.htmlTranslator;
  },

  /**
   * this callback is called from _getHtmlTranslator(), if the translator has been initialized for the very first time,
   * so that this.htmlTranslator != null
   *
   * @private
   */
  _onTranslatorInitializedCb : function() {
    var func;
    while( func = this._onTranslatorInitFuncs.pop() ) {
      try{
        func();
      }catch(e){
        if(bcdui.isDebug){
          bcdui.log.warn("caught exception: " + e.message, e);
        }
      }
    }
  },

  /**
   *
   *  Translates HTML element and its children according to i18n model values,
   *  the method is asynchronous and "schedules" the translation
   *
   * @param {Object} args - Parameter object
   * @param {targetHtmlRef} args.targetHtml          - An existing HTML element this widget should be attached to, provide a dom element, a jQuery element or selector, or an element id. This is prefered over args.elementOrId 
   * @param {HtmlElement|string} args.elementOrId  - ID or HTML element to translate, default "document"
   * @param {string} args.i18nModelId                - model with i18n entries, default "bcdI18nModel"
   * @param {string} args.display                    - original css 'display' value of the HTML element to be set after translation
   * @returns {void}
   *
   */
  translateHTMLElement: function(args){
    if(!args) args = {};
    if(!args.i18nModelId) args.i18nModelId = this._modelDefaultName;
    if(this._getHtmlTranslator()){
      bcdui.i18n._translateHTMLElementImpl(args);
    }else{
      bcdui.factory.objectRegistry.withReadyObjects({ids: args.i18nModelId,fn:bcdui.i18n._translateHTMLElementImpl.bind(undefined,args)});
    }
  },

  /**
   * @private
   */
  _translateHTMLElementImpl : function(args){
    var model=bcdui.factory.objectRegistry.getObject(args.i18nModelId);
    if(model && model.getData()) {
      if (args.targetHtml)
        args.element = bcdui.util._getTargetHtml({targetHtml: args.targetHtml}, "translate_", true);
      else if (!args.elementOrId){
        args.element=document.documentElement;
      }else{
        args.element = bcdui._migPjs._$(args.elementOrId).get(0);
      }
      bcdui.i18n._getHtmlTranslator().translate(args);
      if(args.display != null){
        if(bcdui._migPjs._$(args.element).get(0).style)
          bcdui._migPjs._$(args.element).get(0).style.display=args.display;
      }
    }
  },

  /**
   * Translates the given over HTML element or the whole document
   * without waiting for i18nModel, we rely on it being loaded and executed before. If
   * the catalog is not initialized up to this moment (the catalog
   * initialization is asynchronous) then translation is optionally scheduled to a point
   * when the catalog is loaded.
   *
   * @param {Object} args - Parameter object
   * @param {targetHtmlRef}        args.targetHtml   - An existing HTML element this widget should be attached to, provide a dom element, a jQuery element or selector, or an element id. This is preferred over args.elementOrId
   * @param {HtmlElement|string} args.elementOrId    - deprecated. ID or HTML element to translate, default "document"
   * @param {Object}               args.catalog      - Catalog with i18n entries
   * @param {boolean}              args.doDefer=true - If true (is default) and the i18n catalog is not loaded yet, the translation is deferred and executed once catalog is available
   */
  syncTranslateHTMLElement: function(args){
      if(!args) args={};
      if(args.doDefer === undefined){
        args.doDefer = true;
      }

    //----------------------------------
      // No i18n catalog yet, defer if allowed, do nothing otherwise (and warn)
      if(this._getHtmlTranslator() == null){

        if (args.doDefer) {
          this._onTranslatorInitFuncs.push(function(){
            args.doDefer = false;
            this.syncTranslateHTMLElement(args);
          }.bind(this));
        } else {
          bcdui.log.warn("bcdui.i18n.syncTranslateHTMLElement() called to early. Catalog not initialized yet. Auto-defer was not allowed. ");
        }
        return null;
      }

      //----------------------------------
      // Catalog is there, translate immediately
      // Handle the various ways, the element can be provided
      if (args.targetHtml)
        args.element = bcdui.util._getTargetHtml({targetHtml: args.targetHtml}, "translate_", true);
      else if(!args.elementOrId){
        args.element=document.documentElement;
      }else{
        args.element = typeof args.elementOrId === "string" ? document.getElementById(args.elementOrId) : args.elementOrId;
      }

      // Translate sync
      if(args.element && args.element.nodeType !== 3){ // no translation for TEXT_NODE
        this._getHtmlTranslator().translate(args);
      }
  },

  /**
   * @return {boolean} true, when i18n catalog is loaded and ready to use
   */
  isReady : function(){
    return !!this._getHtmlTranslator();
  },

  /**
   * @private
   */
  _messageFormatToJSPattern: /\{\s*(\d+)\s*(,\s*(\w*)\s*(,([^\}]*))?)?\}/g,

  /**
   * @private
   */
  _quotePattern: /"/g,

    /**
     * formats message
     * @param {string} message
     * @param {any[]} values - Array values to set
     * @param {object} formattingFunctions
     * @example
     * bcdui.i18n.formatMessage( "Successfully updated {0} records in {1,number,#0.00} columns.", [ 3, 2 ] );
     */
  formatMessage: function( message, values, formattingFunctions) {
    var msgTemp = message.replace(bcdui.i18n._quotePattern, "\\\"");
    var msg = msgTemp;
    var regEx = bcdui.i18n._messageFormatToJSPattern;
    var match = regEx.exec(msgTemp);
    formattingFunctions = formattingFunctions || bcdui.i18n.standardFormattingFunctions;

    // run through match capturing groups
    // index 1 = first param in {}, index 3 = 2nd, index 5 = 3rd with _messageFormatToJSPattern regex
    while (match != null) {
      var idx1 = match[1] && !isNaN(parseInt(match[1], 10)) ? parseInt(match[1], 10) : 0;
      var idx3 = match[3] || "";
      var idx5 = match[5] || "";

      // format value with given formatter and replace all original matches with value
      var f = (formattingFunctions[idx3]||formattingFunctions["UNKWON_FORMATTER"])(values, idx1, idx5, idx3);
      // esacpe possible regex chars
      var m = match[0].replace(/[\\^$*+?.()|[\]{}]/g, '\\$&');
      msg = msg.replace(new RegExp(m, 'g'), f);

      match = regEx.exec(msgTemp); // next match
    }
    return msg;
  },

  /**
   * Derived from DoJo library
   * @private
   */
  standardFormattingFunctions: {
     "": function(values, no, pattern, functionName){
      if (no < 0 || no >= values.length) {
        return "[ERROR: value # must be between 0 and " + (values.length - 1) + ", not " + no + "]";
      }
      return values[no];
     },
     /**
      * Derived from DoJo library
      * @private
      */
    "integer": function(values, no, pattern, functionName){
      if (no < 0 || no >= values.length) {
        return "[ERROR: value # must be between 0 and " + (values.length - 1) + ", not " + no + "]";
      }
      return parseInt(values[no], 10);
    },
    /**
     * Derived from DoJo library
     * @private
     */
    "UNKWON_FORMATTER": function(values, no, pattern, functionName){
      return "[UKNOWN FORMATTER: \"" + functionName + "\"]";
    },
    /**
     * Derived from DoJo library
     * @private
     */
    "number": function(values, no, pattern, functionName){
      if (no < 0 || no >= values.length) {
        return "[ERROR: value # must be between 0 and " + (values.length - 1) + ", not " + no + "]";
      }
      bcdui.log.warn("i18n JS API 'format-number' not implemented, return unformatted value");
      return values[no];
    },
   /**
    * Derived from DoJo library
    * Accepts a string formatted according to a profile of ISO8601 as defined by
    * [RFC3339](http://www.ietf.org/rfc/rfc3339.txt), except that partial input is allowed.
    * Can also process dates as specified [by the W3C](http://www.w3.org/TR/NOTE-datetime)
    * The following combinations are valid:
    * dates only
     * | * yyyy
     * | * yyyy-MM
     * | * yyyy-MM-dd
     * times only, with an optional time zone appended
     * | * THH:mm
     * | * THH:mm:ss
     * | * THH:mm:ss.SSS
     *   and "datetimes" which could be any combination of the above
     *   @private
    */
    "dateTime": function(values, no, pattern, functionName){
      if (no < 0 || no >= values.length) {
        return "[ERROR: value # must be between 0 and " + (values.length - 1) + ", not " + no + "]";
      }
      bcdui.log.warn("i18n JS API 'format-dateTime' not implemented, return unformatted value");
      return values[no];
    },
    /**
     * Derived from DoJo library
     * EMPTY API BLOCK: not implemented, returns the value unformatted
     *
     * Accepts a string formatted according to a profile of ISO8601 as defined by
     * [RFC3339](http://www.ietf.org/rfc/rfc3339.txt), except that partial input is allowed.
     * Can also process dates as specified [by the W3C](http://www.w3.org/TR/NOTE-datetime)
     * The following combinations are valid:
     * dates only
      * | * yyyy
      * | * yyyy-MM
      * | * yyyy-MM-dd
      * times only, with an optional time zone appended
      * | * THH:mm
      * | * THH:mm:ss
      * | * THH:mm:ss.SSS
      *   and "datetimes" which could be any combination of the above
     *   @private
     */
    "date": function(values, no, pattern, functionName){
      if (no < 0 || no >= values.length) {
        return "[ERROR: value # must be between 0 and " + (values.length - 1) + ", not " + no + "]";
      }
      bcdui.log.warn("i18n JS API 'format-date' not implemented, return unformatted value");
      return values[no];
    }
  },

  /**
   * Translates and formats if needed the given message id.
   * The function should be used only if bcduiI18Model ready. If
   * the catalog is not initialized up to this moment (the catalog
   * initialization is asychronous) then NULL is returned in production
   * and an error is thrown in debug mode.
   *
   /**
   * @typedef {object} SyncTranslateFormatMessageParam
   * @property {string} [msgid] - the message id
  */

  /**
   * Assumes bcdui.wkModels.bcdI18nModel is ready and synchronously translates and formats the given message id.
   * @param  {(SyncTranslateFormatMessageParam|string)} messageId - Either an object with property msgid, or the messageId itself
   * @returns {string} translated and formated message
   */
  syncTranslateFormatMessage:function(args){
    if(this._getHtmlTranslator() == null){
      bcdui.log.warn("bcdui.i18n.syncTranslateFormatMessage() called to early. Catalog not initialized yet");
      return null;
    }

    if( bcdui.util.isString(args) )
      args = { msgid: args };
    
    if(args.msgid){
      return this._getHtmlTranslator().translateFormatMessage(args.msgid);
    }else{
      return null;
    }
  },

  /**
   * synchronously translates i18n key, please always use bcdTranslate attribute on html for i18n whenever possible.
   * bcdui.is18n.isReady() must be true prior calling this, otherwise catalog is not loaded yet. You can wrap
   * your main init function into bcdui.core.ready() to ensure core resources are initialized prior executing your code.
   *
   * @param {string} key the key to translate
   * @param {string} defaultValue to return in case no translation was found or the i18n model is not ready yet
   * @return {string} translated or default value
   */
  getValue: function(key,defaultValue){
    return bcdui.i18n.syncTranslateFormatMessage({msgid:key}) || defaultValue;
  },

  /**
   * reloads entire page in a given language
   * this function requires the mapped SubjectPreferences servlet and a subjectPreferences.xml holding
   * an entry for <cnf:Setting name="bcd_i18n:lang">
   * @param {string} lang - the language code
   * @return {jqXHR} thenable of the request, it rejects with the jqXHR if the language could not be set, for example with HTTP status 403 for a language which is not allowed
   */
  switchLanguage: function(lang){
    return bcdui.util.setSubjectPreference("bcd_i18n:lang", lang, () => { location.href = location.href; });
  }
});

bcdui.i18n._initializeI18nModul();

//Support email is configured via i18n (for example messages.xml)
//Cannot be done in logging module since that is setup before bcdui
bcdui.wkModels.bcdI18nModel.onceReady(()=>{
  var emailContact = bcdui.i18n.syncTranslateFormatMessage({msgid: "bcd_ErrorEmailContactCcSubject"}) || "";  
  if(bcdui.log && bcdui.log._getBCDAppender() && emailContact && emailContact.firstChild) {
   bcdui.log._getBCDAppender().emailContact =   emailContact.firstChild.nodeValue.split(":")[0];
   bcdui.log._getBCDAppender().emailContactCC = emailContact.firstChild.nodeValue.split(":")[1];
   bcdui.log._getBCDAppender().subject =        emailContact.firstChild.nodeValue.split(":")[2];
  }
});
